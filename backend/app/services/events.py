from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.security import unauthorized
from app.models import RawEvent, Transaction, User
from app.schemas import RawEventCreate, RawEventResult
from app.services import categorizer, deduplicator
from app.services.parser.engine import parse_event
from app.services.transactions import transaction_query, transaction_response


async def record_event(
    session: AsyncSession, user: User, payload: RawEventCreate,
) -> tuple[RawEvent, categorizer.ClassificationRequest | None]:
    event_id = await session.scalar(insert(RawEvent).values(
        **payload.model_dump(), user_id=user.id, space_id=user.space_id, parse_status="failed",
    ).on_conflict_do_nothing(index_elements=[RawEvent.user_id, RawEvent.client_event_id]).returning(RawEvent.id))
    if event_id is None:
        existing = await session.scalars(select(RawEvent).where(
            RawEvent.user_id == user.id, RawEvent.client_event_id == payload.client_event_id,
        ))
        return existing.one(), None

    event = await session.get_one(RawEvent, event_id)
    result = parse_event(payload)
    event.parse_status = result.status
    event.source_channel = result.channel
    event.parse_error = result.error
    parsed = result.transaction
    if parsed is None or result.channel is None:
        return event, None

    classification = None
    transaction = await deduplicator.find_duplicate(session, event, parsed)
    if transaction is None:
        transaction = Transaction(
            id=uuid4(), space_id=user.space_id, user_id=user.id, amount_cents=parsed.amount_cents,
            direction=parsed.direction, merchant=parsed.merchant, account_name=parsed.account_name,
            card_last4=parsed.card_last4, source_channels=[result.channel], occurred_at=parsed.occurred_at,
        )
        classification = await categorizer.classify_locally(session, transaction, parsed.category_hint)
        session.add(transaction)
        await session.flush()
    else:
        event.parse_status = "merged"
        changed_merchant = deduplicator.merge(transaction, parsed, result.channel)
        if (changed_merchant or parsed.category_hint) and transaction.classify_source != "manual":
            classification = await categorizer.classify_locally(session, transaction, parsed.category_hint)
    event.transaction_id = transaction.id
    return event, classification


async def ingest(session: AsyncSession, user: User, payloads: list[RawEventCreate]):
    if not payloads:
        return [], []

    # PostgreSQL row locks serialize event decisions for a member across API
    # processes. NO KEY UPDATE still allows foreign-key references to the user.
    locked_user = await session.scalar(select(User.id).where(
        User.id == user.id, User.space_id == user.space_id, User.is_active.is_(True),
    ).with_for_update(key_share=True))
    if locked_user is None:
        raise unauthorized()

    events = []
    classifications = {}
    for payload in payloads:
        event, classification = await record_event(session, user, payload)
        events.append(event)
        if classification is not None:
            classifications[classification.transaction_id] = classification

    linked_ids = {event.transaction_id for event in events if event.transaction_id is not None}
    transactions = {}
    if linked_ids:
        rows = await session.execute(transaction_query().where(Transaction.id.in_(linked_ids)))
        transactions = {row[0].id: transaction_response(*row) for row in rows}
    results = [RawEventResult(client_event_id=event.client_event_id, raw_event_id=event.id,
                              parse_status=event.parse_status, transaction=transactions.get(event.transaction_id))
               for event in events]
    ai_jobs = [request for key, request in classifications.items()
               if transactions[key].merchant == request.original_merchant
               and transactions[key].category_id is None and transactions[key].classify_source is None]
    await session.commit()
    return results, ai_jobs

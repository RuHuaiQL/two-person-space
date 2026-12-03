from datetime import UTC, datetime, timedelta
from unicodedata import normalize

from sqlalchemy import and_, exists, false, func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import RawEvent, Transaction
from app.services.parser.base import ParsedTransaction
from app.services.parser.engine import WALLET_CHANNELS

WINDOW = timedelta(seconds=30)
SAME_CHANNEL_WINDOW = timedelta(seconds=5)


def normalize_notification(message: str) -> str:
    return "".join(normalize("NFKC", message).split())


async def find_same_channel_duplicate(
    session: AsyncSession, event: RawEvent, parsed: ParsedTransaction,
) -> Transaction | None:
    # The linked event's timestamp matters when a different channel created the transaction.
    captured_at = event.captured_at.astimezone(UTC)
    earliest = captured_at - min(SAME_CHANNEL_WINDOW, captured_at - datetime.min.replace(tzinfo=UTC))
    latest = captured_at + min(SAME_CHANNEL_WINDOW, datetime.max.replace(tzinfo=UTC) - captured_at)
    candidates = await session.execute(
        select(Transaction, RawEvent.raw_text)
        .join(RawEvent, RawEvent.transaction_id == Transaction.id)
        .where(
            Transaction.space_id == event.space_id, Transaction.user_id == event.user_id,
            Transaction.amount_cents == parsed.amount_cents, Transaction.direction == parsed.direction,
            RawEvent.space_id == event.space_id, RawEvent.user_id == event.user_id,
            RawEvent.source_type == event.source_type, RawEvent.source_channel == event.source_channel,
            RawEvent.captured_at.between(earliest, latest),
        )
        .order_by(func.abs(func.extract("epoch", RawEvent.captured_at - captured_at)),
                  Transaction.created_at, Transaction.id)
        .with_for_update(of=Transaction)
    )
    normalized_text = normalize_notification(event.raw_text)
    for transaction, raw_text in candidates:
        if normalize_notification(raw_text) == normalized_text:
            return transaction
    return None


async def find_duplicate(
    session: AsyncSession, event: RawEvent, parsed: ParsedTransaction,
) -> Transaction | None:
    same_channel = await find_same_channel_duplicate(session, event, parsed)
    if same_channel is not None:
        return same_channel

    matching_event = exists().where(
        RawEvent.transaction_id == Transaction.id,
        RawEvent.source_type == event.source_type,
        RawEvent.source_channel == event.source_channel,
    )
    has_linked_event = exists().where(RawEvent.transaction_id == Transaction.id)
    occurred_at = parsed.occurred_at.astimezone(UTC)
    statement = select(Transaction).where(
        Transaction.space_id == event.space_id, Transaction.user_id == event.user_id,
        Transaction.amount_cents == parsed.amount_cents, Transaction.direction == parsed.direction,
        Transaction.occurred_at >= max(occurred_at, datetime.min.replace(tzinfo=UTC) + WINDOW) - WINDOW,
        Transaction.occurred_at <= min(occurred_at, datetime.max.replace(tzinfo=UTC) - WINDOW) + WINDOW,
        Transaction.is_ignored == false(), Transaction.is_manual.is_(False),
        or_(and_(has_linked_event, ~matching_event), and_(
            ~has_linked_event, func.jsonb_array_length(Transaction.source_channels) > 0,
            ~Transaction.source_channels.contains([event.source_channel]),
        )),
    ).order_by(
        func.abs(func.extract("epoch", Transaction.occurred_at - occurred_at)),
        Transaction.created_at, Transaction.id,
    ).limit(1).with_for_update()
    return await session.scalar(statement)


def merge(transaction: Transaction, parsed: ParsedTransaction, channel: str) -> bool:
    previous_merchant = transaction.merchant
    if parsed.merchant and (channel in WALLET_CHANNELS or not transaction.merchant):
        transaction.merchant = parsed.merchant
    if parsed.card_last4:
        transaction.card_last4 = parsed.card_last4
        transaction.account_name = parsed.account_name
    elif parsed.account_name and not transaction.card_last4:
        if channel not in WALLET_CHANNELS or not transaction.account_name:
            transaction.account_name = parsed.account_name
    transaction.source_channels = list(dict.fromkeys([*transaction.source_channels, channel]))
    transaction.updated_at = func.clock_timestamp()
    return previous_merchant != transaction.merchant

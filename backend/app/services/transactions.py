from datetime import date, datetime, time, timedelta
from uuid import UUID
from zoneinfo import ZoneInfo

from fastapi import HTTPException
from sqlalchemy import func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Category, Transaction, User
from app.schemas import TransactionResponse

LEDGER_TZ = ZoneInfo("Asia/Shanghai")
TRANSACTION_ORDER = (Transaction.occurred_at.desc(), Transaction.id.desc())


def date_filters(start_date: date | None, end_date: date | None):
    if start_date and end_date and start_date > end_date:
        raise HTTPException(status_code=422, detail="start_date must be on or before end_date")
    if start_date and start_date != date.min:
        yield Transaction.occurred_at >= datetime.combine(start_date, time.min, LEDGER_TZ)
    if end_date and end_date != date.max:
        yield Transaction.occurred_at < datetime.combine(end_date + timedelta(days=1), time.min, LEDGER_TZ)


def visible_transactions(user: User):
    return (Transaction.space_id == user.space_id,
            or_(Transaction.visibility == "shared", Transaction.user_id == user.id))


def transaction_query():
    return (select(Transaction, User.display_name, Category.name)
        .join(User, User.id == Transaction.user_id)
        .outerjoin(Category, Category.id == Transaction.category_id))


def transaction_response(transaction, user_display_name, category_name) -> TransactionResponse:
    fields = TransactionResponse.model_fields.keys() - {"user_display_name", "category_name"}
    return TransactionResponse(user_display_name=user_display_name, category_name=category_name,
                               **{field: getattr(transaction, field) for field in fields})


async def transaction_detail(session: AsyncSession, transaction_id: UUID) -> TransactionResponse:
    row = (await session.execute(transaction_query().where(Transaction.id == transaction_id))).one()
    return transaction_response(*row)


async def check_category(session: AsyncSession, user: User, category_id: UUID | None, direction: str) -> None:
    if category_id is None:
        return
    category = await session.scalar(select(Category.id).where(
        Category.id == category_id, Category.space_id == user.space_id, Category.direction == direction,
    ))
    if category is None:
        raise HTTPException(status_code=422, detail="Category must belong to this space and direction")


async def edit_transaction(session: AsyncSession, user: User, transaction_id: UUID, changes: dict):
    transaction = await session.scalar(select(Transaction).where(
        *visible_transactions(user), Transaction.id == transaction_id,
    ).with_for_update())
    if transaction is None:
        raise HTTPException(status_code=404, detail="Transaction not found")

    new_direction = changes.get("direction", transaction.direction)
    if "category_id" in changes:
        await check_category(session, user, changes["category_id"], new_direction)
        transaction.classify_source = "manual"
    elif new_direction != transaction.direction:
        changes["category_id"] = None
        transaction.classify_source = None

    for field, value in changes.items():
        setattr(transaction, field, value)
    if changes:
        transaction.updated_at = func.clock_timestamp()
    await session.flush()
    return await transaction_detail(session, transaction.id)

import csv
from datetime import date, timedelta
from io import StringIO
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Category, Transaction, User
from app.schemas import CategoryStats, Granularity, MemberStats, StatsSummary, TrendPoint, TrendResponse
from app.services.transactions import LEDGER_TZ, TRANSACTION_ORDER, date_filters, transaction_query, visible_transactions


def scoped_records(user: User, start: date | None, end: date | None, member_id: UUID | None):
    filters = [*visible_transactions(user), *date_filters(start, end), Transaction.is_ignored.is_(False)]
    if member_id is not None:
        filters.append(Transaction.user_id == member_id)
    return filters


async def summary(session: AsyncSession, user: User, start: date, end: date, member_id: UUID | None) -> StatsSummary:
    filters = scoped_records(user, start, end, member_id)
    members_query = select(User.id, User.display_name).where(User.space_id == user.space_id).order_by(User.username)
    if member_id is not None:
        members_query = members_query.where(User.id == member_id)
    members = {key: MemberStats(user_id=key, display_name=name)
               for key, name in (await session.execute(members_query)).all()}
    grouped = await session.execute(select(
        Transaction.user_id, Transaction.direction, Category.id, Category.name,
        func.sum(Transaction.amount_cents), func.count(),
    ).select_from(Transaction).outerjoin(Category, Category.id == Transaction.category_id)
        .where(*filters, Transaction.direction.in_(("expense", "income")))
        .group_by(Transaction.user_id, Transaction.direction, Category.id, Category.name))
    categories: dict[UUID | None, CategoryStats] = {}
    for key, direction, category_id, category_name, total, count in grouped:
        member = members[key]
        member.count += count
        if direction == "income":
            member.income_cents += int(total)
        else:
            member.expense_cents += int(total)
            category = categories.setdefault(category_id, CategoryStats(
                category_id=category_id, category_name=category_name or "未标注",
            ))
            category.expense_cents += int(total)
            category.count += count

    expense = sum(member.expense_cents for member in members.values())
    income = sum(member.income_cents for member in members.values())
    ordered_categories = sorted(categories.values(), key=lambda category: (-category.expense_cents, category.category_name))
    for category in ordered_categories:
        category.ratio = category.expense_cents / expense
    return StatsSummary(total_expense_cents=expense, total_income_cents=income, net_cents=income - expense,
                        transaction_count=sum(member.count for member in members.values()),
                        by_member=list(members.values()), by_category=ordered_categories)


async def trend(
    session: AsyncSession, user: User, start: date, end: date, member_id: UUID | None, granularity: Granularity,
) -> TrendResponse:
    filters = scoped_records(user, start, end, member_id)
    # Reuse the same expression, including bind parameters, in GROUP BY.
    period = func.date_trunc(granularity, func.timezone(LEDGER_TZ.key, Transaction.occurred_at)).label("period")
    rows = await session.execute(select(period, Transaction.direction, func.sum(Transaction.amount_cents))
        .where(*filters, Transaction.direction.in_(("expense", "income")))
        .group_by(period, Transaction.direction))
    totals = {(bucket.date(), direction): int(amount) for bucket, direction, amount in rows}
    points = []
    current = start if granularity == "day" else start.replace(day=1)
    while current <= end:
        label = current.isoformat() if granularity == "day" else current.isoformat()[:7]
        points.append(TrendPoint(period=label, expense_cents=totals.get((current, "expense"), 0),
                                 income_cents=totals.get((current, "income"), 0)))
        if granularity == "day":
            if current == end:
                break
            current += timedelta(days=1)
        else:
            if current.year == end.year and current.month == end.month:
                break
            current = date(current.year + 1, 1, 1) if current.month == 12 else current.replace(month=current.month + 1)
    return TrendResponse(granularity=granularity, points=points)


def spreadsheet_safe(value):
    if isinstance(value, str) and (value.startswith(("\t", "\r", "\n")) or value.lstrip().startswith(("=", "+", "-", "@"))):
        return "'" + value
    return value


async def export_csv(session: AsyncSession, user: User, start: date | None, end: date | None, member_id: UUID | None) -> bytes:
    rows = await session.execute(transaction_query().where(*scoped_records(user, start, end, member_id))
                                 .order_by(*TRANSACTION_ORDER))
    with StringIO(newline="") as output:
        writer = csv.writer(output)
        writer.writerow(("occurred_at", "user_display_name", "direction", "amount_cents", "currency", "category_name",
                         "merchant", "account_name", "card_last4", "note", "source_channels"))
        for transaction, user_display_name, category_name in rows:
            writer.writerow(map(spreadsheet_safe, (
                transaction.occurred_at.astimezone(LEDGER_TZ).isoformat(), user_display_name, transaction.direction,
                transaction.amount_cents, transaction.currency, category_name or "未标注", transaction.merchant,
                transaction.account_name, transaction.card_last4, transaction.note, "/".join(transaction.source_channels),
            )))
        return output.getvalue().encode("utf-8-sig")

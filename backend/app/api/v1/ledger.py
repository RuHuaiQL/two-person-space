from datetime import date
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, BackgroundTasks, HTTPException, Query, Request, Response
from sqlalchemy import delete, func, or_, select
from sqlalchemy.dialects.postgresql import insert

from app.api.dependencies import AppSettings, CurrentUser, Session
from app.models import Category, Transaction
from app.schemas import (
    BatchResult, CategoryCreate, CategoryResponse, Direction, EventBatch, Granularity,
    RawEventCreate, RawEventResult, StatsSummary, TransactionCreate, TransactionList,
    TransactionPatch, TransactionResponse, TrendResponse,
)
from app.services import stats
from app.services.categorizer import classify_pending
from app.services.events import ingest
from app.services.transactions import (
    TRANSACTION_ORDER, check_category, date_filters, edit_transaction, transaction_detail,
    transaction_query, transaction_response, visible_transactions,
)

router = APIRouter(prefix="/ledger")


@router.post("/events", tags=["LedgerEvents"])
async def post_event(
    payload: RawEventCreate, request: Request, background: BackgroundTasks,
    session: Session, user: CurrentUser, settings: AppSettings,
) -> RawEventResult:
    results, jobs = await ingest(session, user, [payload])
    if jobs and settings.llm_api_key.get_secret_value():
        background.add_task(classify_pending, request.app.state.sessions, settings, jobs)
    return results[0]


@router.post("/events/batch", tags=["LedgerEvents"])
async def post_events(
    payload: EventBatch, request: Request, background: BackgroundTasks,
    session: Session, user: CurrentUser, settings: AppSettings,
) -> BatchResult:
    results, jobs = await ingest(session, user, payload.events)
    if jobs and settings.llm_api_key.get_secret_value():
        background.add_task(classify_pending, request.app.state.sessions, settings, jobs)
    return BatchResult(results=results)


@router.get("/transactions", tags=["Transactions"])
async def list_transactions(
    session: Session, user: CurrentUser, start_date: date | None = None, end_date: date | None = None,
    user_id: UUID | None = None, category_id: UUID | None = None, direction: Direction | None = None,
    keyword: str | None = None, include_ignored: bool = False,
    page: Annotated[int, Query(ge=1)] = 1, page_size: Annotated[int, Query(ge=1, le=200)] = 30,
) -> TransactionList:
    filters = [*visible_transactions(user), *date_filters(start_date, end_date)]
    if not include_ignored:
        filters.append(Transaction.is_ignored.is_(False))
    if user_id is not None:
        filters.append(Transaction.user_id == user_id)
    if category_id is not None:
        filters.append(Transaction.category_id == category_id)
    if direction is not None:
        filters.append(Transaction.direction == direction)
    if keyword:
        if "\x00" in keyword:
            raise HTTPException(status_code=422, detail="Invalid keyword")
        filters.append(or_(Transaction.merchant.icontains(keyword, autoescape=True),
                           Transaction.note.icontains(keyword, autoescape=True)))

    total = await session.scalar(select(func.count()).select_from(Transaction).where(*filters))
    offset = (page - 1) * page_size
    items = []
    if offset < total:
        rows = await session.execute(transaction_query().where(*filters).order_by(*TRANSACTION_ORDER)
                                     .offset(offset).limit(page_size))
        items = [transaction_response(*row) for row in rows]
    return TransactionList(items=items, total=total, page=page, page_size=page_size)


@router.post("/transactions", status_code=201, tags=["Transactions"])
async def create_transaction(payload: TransactionCreate, session: Session, user: CurrentUser) -> TransactionResponse:
    await check_category(session, user, payload.category_id, payload.direction)
    transaction = Transaction(
        **payload.model_dump(), space_id=user.space_id, user_id=user.id,
        is_manual=True, classify_source="manual" if payload.category_id else None,
    )
    session.add(transaction)
    await session.flush()
    result = await transaction_detail(session, transaction.id)
    await session.commit()
    return result


@router.patch("/transactions/{transaction_id}", tags=["Transactions"])
async def patch_transaction(
    transaction_id: UUID, payload: TransactionPatch, session: Session, user: CurrentUser,
) -> TransactionResponse:
    result = await edit_transaction(session, user, transaction_id, payload.model_dump(exclude_unset=True))
    await session.commit()
    return result


@router.delete("/transactions/{transaction_id}", status_code=204, tags=["Transactions"])
async def delete_transaction(transaction_id: UUID, session: Session, user: CurrentUser) -> Response:
    deleted_id = await session.scalar(delete(Transaction).where(
        *visible_transactions(user), Transaction.id == transaction_id,
    ).returning(Transaction.id))
    if deleted_id is None:
        raise HTTPException(status_code=404, detail="Transaction not found")
    await session.commit()
    return Response(status_code=204)


@router.get("/categories", tags=["Categories"])
async def list_categories(session: Session, user: CurrentUser) -> list[CategoryResponse]:
    rows = await session.scalars(select(Category).where(Category.space_id == user.space_id)
                                 .order_by(Category.direction, Category.sort_order, Category.name))
    return [CategoryResponse.model_validate(category) for category in rows]


@router.post("/categories", status_code=201, tags=["Categories"])
async def create_category(payload: CategoryCreate, session: Session, user: CurrentUser) -> CategoryResponse:
    category = await session.scalar(insert(Category).values(**payload.model_dump(), space_id=user.space_id)
        .on_conflict_do_nothing(index_elements=[Category.space_id, Category.name, Category.direction])
        .returning(Category))
    if category is None:
        raise HTTPException(status_code=409, detail="Category already exists for this direction")
    result = CategoryResponse.model_validate(category)
    await session.commit()
    return result


@router.get("/stats/summary", tags=["Stats"])
async def summary(
    session: Session, user: CurrentUser, start_date: date, end_date: date, user_id: UUID | None = None,
) -> StatsSummary:
    return await stats.summary(session, user, start_date, end_date, user_id)


@router.get("/stats/trend", tags=["Stats"])
async def trend(
    session: Session, user: CurrentUser, granularity: Granularity, start_date: date, end_date: date,
    user_id: UUID | None = None,
) -> TrendResponse:
    return await stats.trend(session, user, start_date, end_date, user_id, granularity)


@router.get("/export.csv", response_class=Response, tags=["Stats"])
async def export_csv(
    session: Session, user: CurrentUser, start_date: date | None = None, end_date: date | None = None,
    user_id: UUID | None = None,
) -> Response:
    return Response(await stats.export_csv(session, user, start_date, end_date, user_id),
                    media_type="text/csv", headers={"Content-Disposition": 'attachment; filename="duoledger.csv"'})

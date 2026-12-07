import asyncio
import json
import re
from dataclasses import dataclass
from uuid import UUID

import httpx
from sqlalchemy import func, select, update
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker
from sqlalchemy.exc import SQLAlchemyError

from app.core.config import Settings
from app.models import Category, CategoryRule, Transaction

EXPENSE_KEYWORDS = {
    "餐饮": ("美团", "饿了么", "瑞幸", "星巴克", "餐馆", "餐厅", "咖啡", "外卖"),
    "交通": ("滴滴", "地铁", "高铁", "加油", "停车", "公交"),
    "购物": ("京东", "淘宝", "拼多多", "天猫"),
    "日用": ("盒马", "超市", "便利店"),
    "居家水电": ("电费", "水费", "燃气"),
    "医疗健康": ("医院", "药店", "诊所"),
    "娱乐休闲": ("电影院", "游戏"),
}
SENSITIVE_MERCHANT = re.compile(r"余额|尾号|账户|账号|银行卡|卡号|手机号|电话号码|验证码|动态密码")


@dataclass(frozen=True, slots=True)
class ClassificationRequest:
    transaction_id: UUID
    space_id: UUID
    original_merchant: str
    merchant: str
    amount_cents: int
    direction: str
    categories: dict[str, UUID]


async def classify_locally(
    session: AsyncSession, transaction: Transaction, hint: str | None,
) -> ClassificationRequest | None:
    allowed = dict((await session.execute(select(Category.name, Category.id).where(
        Category.space_id == transaction.space_id, Category.direction == transaction.direction,
    ).order_by(Category.sort_order, Category.name))).all())
    original_merchant = transaction.merchant or ""
    merchant = original_merchant.casefold()
    matched = None
    if merchant:
        rules = (await session.execute(select(CategoryRule.keyword, CategoryRule.category_id)
            .join(Category, Category.id == CategoryRule.category_id)
            .where(CategoryRule.space_id == transaction.space_id, Category.space_id == transaction.space_id,
                   Category.direction == transaction.direction)
            .order_by(CategoryRule.priority, CategoryRule.keyword))).all()
        matched = next((category_id for keyword, category_id in rules if keyword and keyword.casefold() in merchant), None)

    if matched is None and hint:
        matched = allowed.get(hint)
    if matched is None and transaction.direction == "expense":
        matched = next((allowed[name] for name, words in EXPENSE_KEYWORDS.items()
                        if name in allowed and any(word in merchant for word in words)), None)

    transaction.category_id = matched
    transaction.classify_source = "rule" if matched is not None else None
    if matched is not None or not allowed:
        return None

    # Merchant text is parsed locally. Strip any digits and suppress fields
    # containing labels for account details before sending it outside the service.
    if SENSITIVE_MERCHANT.search(merchant):
        return None
    clean_merchant = re.sub(r"\d+", "", original_merchant).strip()
    if not clean_merchant:
        return None
    return ClassificationRequest(
        transaction.id, transaction.space_id, original_merchant, clean_merchant,
        transaction.amount_cents, transaction.direction, allowed,
    )


async def classify_with_ai(
    sessions: async_sessionmaker[AsyncSession], settings: Settings, request: ClassificationRequest,
) -> None:
    yuan, cents = divmod(request.amount_cents, 100)
    data = {
        "merchant": request.merchant,
        "amount_yuan": f"{yuan}.{cents:02d}",
        "direction": request.direction,
        "allowed_categories": list(request.categories),
    }
    body = {"model": settings.llm_model, "temperature": 0, "messages": [
        {"role": "system", "content": "从 allowed_categories 选择最合适的一项。只输出分类名。"},
        {"role": "user", "content": json.dumps(data, ensure_ascii=False)},
    ]}
    model = settings.llm_model.casefold()
    if "glm-4.7" in model or "glm-4.5" in model:
        body["thinking"] = {"type": "disabled"}
    timeout = 8
    try:
        async with asyncio.timeout(timeout):
            async with httpx.AsyncClient(timeout=timeout) as client:
                response = await client.post(
                    f"{settings.llm_base_url.rstrip('/')}/chat/completions",
                    headers={"Authorization": f"Bearer {settings.llm_api_key.get_secret_value()}"},
                    json=body,
                )
                response.raise_for_status()
                name = response.json()["choices"][0]["message"]["content"]
    except (TimeoutError, httpx.HTTPError, ValueError, KeyError, IndexError, TypeError):
        return
    if not isinstance(name, str):
        return
    name = re.sub(r"""^[\s"'“”‘’]+|[\s"'“”‘’]+$""", "", name)
    if (category_id := request.categories.get(name)) is None:
        return

    # A later manual correction or a merge with better data wins over the async result.
    try:
        async with sessions.begin() as session:
            await session.execute(update(Transaction).where(
                Transaction.id == request.transaction_id, Transaction.space_id == request.space_id,
                Transaction.merchant.is_not_distinct_from(request.original_merchant),
                Transaction.direction == request.direction, Transaction.amount_cents == request.amount_cents,
                Transaction.category_id.is_(None), Transaction.classify_source.is_(None),
                Transaction.is_ignored.is_(False),
            ).values(category_id=category_id, classify_source="ai", updated_at=func.clock_timestamp()))
    except SQLAlchemyError:
        return


async def classify_pending(sessions, settings: Settings, requests: list[ClassificationRequest]) -> None:
    concurrency = asyncio.Semaphore(4)

    async def classify(request):
        async with concurrency:
            await classify_with_ai(sessions, settings, request)

    async with asyncio.TaskGroup() as tasks:
        for request in requests:
            tasks.create_task(classify(request))

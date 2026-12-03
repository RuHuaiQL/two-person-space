import json
from types import SimpleNamespace
from uuid import uuid4

import httpx
from pydantic import SecretStr
from sqlalchemy import select

from app.models import Category, CategoryRule
from app.services import categorizer
from test_events import LEDGER, post_event


async def test_ai_payload_and_local_rule_priority(ledger, sample_events, monkeypatch):
    ledger.settings.llm_api_key = SecretStr("test-llm-key")
    requests = []
    wallet = sample_events[0]["payload"]

    def mock_completion(request):
        messages = json.loads(request.content)["messages"]
        prompt = json.loads(messages[1]["content"])
        requests.append(prompt)
        choice = "日用" if len(requests) == 1 else "不存在的分类"
        return httpx.Response(200, json={"choices": [{"message": {"content": choice}}]})

    monkeypatch.setattr(categorizer, "httpx", SimpleNamespace(
        AsyncClient=lambda **kwargs: httpx.AsyncClient(transport=httpx.MockTransport(mock_completion), **kwargs),
        HTTPError=httpx.HTTPError,
    ))
    paid = "微信支付：已向青石铺4321付款38.50元，账户余额12000.00元，手机号13800138000"
    result = await post_event(ledger, {**wallet, "raw_text": paid})
    assert result["transaction"]["category_id"] is None
    assert result["transaction"]["classify_source"] is None
    assert len(requests) == 1
    assert requests[0].keys() == {"merchant", "amount_yuan", "direction", "allowed_categories"}
    assert requests[0]["merchant"] == "青石铺" and requests[0]["amount_yuan"] == "38.50"
    assert "日用" in requests[0]["allowed_categories"]
    assert all(value not in json.dumps(requests[0]) for value in ("4321", "12000", "13800138000"))

    invalid = await post_event(ledger, {**wallet, "client_event_id": str(uuid4()),
                                       "raw_text": "微信支付：已向蓝石铺付款39.50元"})
    assert invalid["transaction"]["category_id"] is None
    async with ledger.sessions.begin() as session:
        food = await session.scalar(select(Category).where(Category.name == "餐饮"))
        session.add(CategoryRule(space_id=food.space_id, keyword="石铺", category_id=food.id, priority=10))

    local = await post_event(ledger, {**wallet, "client_event_id": str(uuid4()),
                                     "raw_text": "微信支付：已向青石铺付款40.50元"})
    assert local["transaction"]["classify_source"] == "rule"
    assert local["transaction"]["category_name"] == "餐饮"
    assert len(requests) == 2
    records = (await ledger.http.get(f"{LEDGER}/transactions", headers=ledger.auth_a)).json()["items"]
    by_amount = {record["amount_cents"]: record for record in records}
    assert by_amount[3850]["category_name"] == "日用" and by_amount[3850]["classify_source"] == "ai"
    assert by_amount[3950]["category_id"] is None and by_amount[3950]["classify_source"] is None


async def test_unlabeled_events_skip_ai_without_usable_merchant(ledger, sample_events, monkeypatch):
    ledger.settings.llm_api_key = SecretStr("test-llm-key")

    async def unexpected_ai(*args):
        raise AssertionError("An event without usable merchant text scheduled AI classification")

    monkeypatch.setattr(categorizer, "classify_pending", unexpected_ai)
    wallet = sample_events[0]["payload"]
    for text, direction in [
        ("微信支付：已支付¥8", "expense"),
        ("微信支付：收款到账¥15", "income"),
        ("微信支付：已向4321付款¥16", "expense"),
        ("微信支付：已向账户4321付款¥17", "expense"),
    ]:
        result = await post_event(ledger, {**wallet, "client_event_id": str(uuid4()), "raw_text": text})
        assert result["parse_status"] == "parsed"
        transaction = result["transaction"]
        assert transaction["direction"] == direction
        assert transaction["category_id"] is None
        assert transaction["category_name"] is None
        assert transaction["classify_source"] is None


async def test_parser_hints_still_classify_without_merchant(ledger, sample_events):
    wallet, bank = [sample["payload"] for sample in sample_events[:2]]
    for payload, category_name in [
        ({**wallet, "raw_text": "微信支付：零钱提现18.01元"}, "转账还款"),
        ({**bank, "raw_text": "【招商银行】尾号4321的账户代发工资收入5000元"}, "工资收入"),
    ]:
        result = await post_event(ledger, payload)
        transaction = result["transaction"]
        assert transaction["merchant"] is None
        assert transaction["category_name"] == category_name
        assert transaction["classify_source"] == "rule"

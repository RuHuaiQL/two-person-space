import asyncio
from datetime import datetime, timedelta
from uuid import uuid4

import pytest
from sqlalchemy import func, select

from app.models import RawEvent, Transaction

LEDGER = "/api/v1/ledger"


async def post_event(ledger, payload, *, headers=None):
    response = await ledger.http.post(f"{LEDGER}/events", headers=headers or ledger.auth_a, json=payload)
    assert response.status_code == 200, response.text
    return response.json()


async def counts(ledger):
    async with ledger.sessions() as session:
        return (await session.scalar(select(func.count()).select_from(RawEvent)),
                await session.scalar(select(func.count()).select_from(Transaction)))


async def test_all_eight_published_samples(ledger, sample_events):
    assert len(sample_events) == 8
    seen = {}
    for sample in sample_events:
        actual = await post_event(ledger, sample["payload"])
        expected = sample["expected"]
        assert actual["parse_status"] == expected["parse_status"], sample["case_name"]
        transaction = actual["transaction"]
        for field in ("direction", "amount_cents", "card_last4"):
            if field in expected:
                assert transaction[field] == expected[field], sample["case_name"]
        if "source_channel" in expected:
            assert expected["source_channel"] in transaction["source_channels"]
        if "merchant_contains" in expected:
            assert expected["merchant_contains"] in transaction["merchant"]
        if "merges_with_case" in expected:
            original = seen[expected["merges_with_case"]]["transaction"]
            assert transaction["id"] == original["id"]
            assert set(expected["source_channels_contains"]) <= set(transaction["source_channels"])
            assert transaction["merchant"] == "瑞幸咖啡"
            assert transaction["account_name"] == "招商银行(4321)"
            assert transaction["category_name"] == "餐饮"
        if expected["parse_status"] == "ignored":
            assert transaction is None
        seen[sample["case_name"]] = actual
    assert await counts(ledger) == (8, 6)
    async with ledger.sessions() as session:
        recorded = {str(event.client_event_id): event for event in (await session.scalars(select(RawEvent))).all()}
        for sample in sample_events:
            payload = sample["payload"]
            assert recorded[payload["client_event_id"]].raw_text == payload["raw_text"]


async def test_idempotency_is_atomic_and_per_user(ledger, sample_events):
    payload = sample_events[0]["payload"]
    results = await asyncio.gather(*(post_event(ledger, payload) for _ in range(4)))
    retry = await post_event(ledger, {**payload, "raw_text": "替换内容"})
    assert all(result == retry for result in results)
    assert await counts(ledger) == (1, 1)
    second = await post_event(ledger, payload, headers=ledger.auth_b)
    assert second["transaction"]["user_id"] == ledger.user_b
    assert second["raw_event_id"] != retry["raw_event_id"]
    assert await counts(ledger) == (2, 2)


async def test_concurrent_cross_channel_and_repeated_channel(ledger, sample_events):
    wallet, bank = [sample["payload"] for sample in sample_events[:2]]
    results = await asyncio.gather(post_event(ledger, wallet), post_event(ledger, bank))
    assert {result["parse_status"] for result in results} == {"parsed", "merged"}
    merged = next(result["transaction"] for result in results if result["parse_status"] == "merged")
    assert merged["merchant"] == "瑞幸咖啡"
    assert merged["account_name"] == "招商银行(4321)"
    same_channel = await post_event(ledger, {
        **wallet, "client_event_id": str(uuid4()), "raw_text": "微信支付：已向另一商户付款38.50元",
    })
    assert same_channel["parse_status"] == "parsed"
    assert same_channel["transaction"]["id"] != merged["id"]
    assert await counts(ledger) == (3, 2)


@pytest.mark.parametrize(("delay_ms", "different_text", "expected"), [
    (5, False, "merged"), (5000, False, "merged"), (-5000, False, "merged"),
    (5001, False, "parsed"), (5, True, "parsed"),
])
async def test_same_channel_duplicate_window(ledger, sample_events, delay_ms, different_text, expected):
    wallet = {**sample_events[0]["payload"], "raw_text": "微信支付：已支付¥6.30，商户：早餐店"}
    original = await post_event(ledger, wallet)
    merchant = "其他店" if different_text else "早餐店"
    payload = {
        **wallet, "client_event_id": str(uuid4()), "raw_text": f"微信支付: 已支付¥6.30,\t商户: {merchant}",
        "captured_at": (datetime.fromisoformat(wallet["captured_at"]) + timedelta(milliseconds=delay_ms)).isoformat(),
    }
    second = await post_event(ledger, payload)
    assert second["parse_status"] == expected
    assert (second["transaction"]["id"] == original["transaction"]["id"]) == (expected == "merged")
    assert await counts(ledger) == (2, 1 if expected == "merged" else 2)


async def test_concurrent_same_channel_duplicate_is_per_user(ledger, sample_events):
    wallet = sample_events[0]["payload"]
    repeated = {**wallet, "client_event_id": str(uuid4()), "raw_text": wallet["raw_text"].replace("：", ": ")}
    first, second = await asyncio.gather(post_event(ledger, wallet), post_event(ledger, repeated))
    assert {first["parse_status"], second["parse_status"]} == {"parsed", "merged"}
    assert first["transaction"]["id"] == second["transaction"]["id"]
    other_member = await post_event(ledger, repeated, headers=ledger.auth_b)
    assert other_member["parse_status"] == "parsed"
    assert other_member["transaction"]["id"] != first["transaction"]["id"]
    assert await counts(ledger) == (3, 2)


async def test_same_channel_uses_linked_event_time(ledger, sample_events):
    wallet, bank = [sample["payload"] for sample in sample_events[:2]]
    first = await post_event(ledger, bank)
    second = await post_event(ledger, wallet)
    repeated = await post_event(ledger, {**wallet, "client_event_id": str(uuid4())})
    assert second["parse_status"] == repeated["parse_status"] == "merged"
    assert first["transaction"]["id"] == second["transaction"]["id"] == repeated["transaction"]["id"]
    assert await counts(ledger) == (3, 1)


@pytest.mark.parametrize("seconds, expected", [(30, "merged"), (31, "parsed")])
async def test_batch_order_and_window(ledger, sample_events, seconds, expected):
    wallet, bank = [sample["payload"] for sample in sample_events[:2]]
    bank = {**bank, "captured_at": (datetime.fromisoformat(wallet["captured_at"]) + timedelta(seconds=seconds)).isoformat()}
    result = await ledger.http.post(f"{LEDGER}/events/batch", headers=ledger.auth_a,
                                    json={"events": [bank, wallet, bank]})
    assert result.status_code == 200, result.text
    first, second, retry = result.json()["results"]
    assert first == retry
    assert first["parse_status"] == "parsed"
    assert second["parse_status"] == expected
    assert await counts(ledger) == (2, 1 if expected == "merged" else 2)
    if expected == "merged":
        assert first["transaction"] == second["transaction"]
        assert second["transaction"]["category_name"] == "餐饮"


async def test_failed_events_are_retained_and_validation_is_private(ledger, sample_events):
    payload = sample_events[0]["payload"]
    failed = await post_event(ledger, {**payload, "raw_text": "微信支付：已支付，金额缺失"})
    assert failed["parse_status"] == "failed" and failed["transaction"] is None
    async with ledger.sessions() as session:
        event = (await session.scalars(select(RawEvent))).one()
        assert event.source_channel == "wechat" and event.parse_error
    empty = await ledger.http.post(f"{LEDGER}/events/batch", headers=ledger.auth_a, json={"events": []})
    assert empty.json() == {"results": []}
    oversized = await ledger.http.post(f"{LEDGER}/events/batch", headers=ledger.auth_a, json={"events": [payload] * 101})
    assert oversized.status_code == 422
    assert payload["raw_text"] not in oversized.text
    naive = await ledger.http.post(f"{LEDGER}/events", headers=ledger.auth_a,
                                   json={**payload, "captured_at": "2026-11-25T12:00:00"})
    assert naive.status_code == 422
    assert await counts(ledger) == (1, 0)


async def test_bank_app_notification_is_ingested_and_merges_with_sms(ledger, sample_events):
    bank = sample_events[1]["payload"]
    notification = {**bank, "client_event_id": str(uuid4()), "source_type": "notification",
                    "package_name": "cmb.pb", "sender": None}
    first = await post_event(ledger, notification)
    second = await post_event(ledger, bank)
    assert first["parse_status"] == "parsed" and second["parse_status"] == "merged"
    assert first["transaction"]["id"] == second["transaction"]["id"]
    assert second["transaction"]["source_channels"] == ["cmb"]
    assert second["transaction"]["card_last4"] == "4321"
    assert await counts(ledger) == (2, 1)

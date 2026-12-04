import csv
import io
from copy import deepcopy
from uuid import UUID, uuid4

import jwt
import yaml
from fastapi.openapi.utils import get_openapi
from httpx import ASGITransport, AsyncClient
from jsonschema import Draft202012Validator, FormatChecker
from sqlalchemy import select

from app.core.config import SPEC_DIR
from app.main import create_app
from app.models import RawEvent, Space, Transaction, User
from conftest import PASSWORD_A
from test_events import LEDGER, post_event

AUTH = "/api/v1/auth"
DAY = {"start_date": "2026-11-25", "end_date": "2026-11-25"}


def check_schema(document, path, method, status, body):
    def normalize(schema):
        if isinstance(schema, list):
            return [normalize(item) for item in schema]
        if isinstance(schema, dict):
            result = {key: normalize(value) for key, value in schema.items() if key != "nullable"}
            return {"anyOf": [result, {"type": "null"}]} if schema.get("nullable") else result
        return schema

    operation = document["paths"][path][method]
    schema = deepcopy(operation["responses"][str(status)]["content"]["application/json"]["schema"])
    schema["components"] = document["components"]
    Draft202012Validator(normalize(schema), format_checker=FormatChecker()).validate(body)


async def test_openapi_contract_and_authentication(ledger):
    document = yaml.safe_load((SPEC_DIR / "docs" / "openapi.yaml").read_text(encoding="utf-8"))
    served = await ledger.http.get("/api/openapi.json")
    assert served.json() == document
    app = create_app(ledger.settings)
    actual_paths = get_openapi(title=app.title, version=app.version, routes=app.routes)["paths"]
    assert {key: set(value) for key, value in actual_paths.items()} == {
        key: set(value) for key, value in document["paths"].items()
    }
    healthy = await ledger.http.get("/api/v1/health")
    assert healthy.json() == {"status": "ok", "version": "1.0.0"}
    check_schema(document, "/api/v1/health", "get", 200, healthy.json())
    assert (await ledger.http.get(f"{AUTH}/me")).status_code == 401
    assert (await ledger.http.post(f"{AUTH}/register", json={})).status_code == 404
    bad = await ledger.http.post(f"{AUTH}/login", json={"username": "user_a", "password": "wrong"})
    assert bad.status_code == 401
    login = await ledger.http.post(f"{AUTH}/login", json={"username": "user_a", "password": PASSWORD_A})
    credentials = login.json()
    check_schema(document, f"{AUTH}/login", "post", 200, credentials)
    for kind, days in (("access", 7), ("refresh", 30)):
        claims = jwt.decode(credentials[f"{kind}_token"], options={"verify_signature": False})
        assert claims["exp"] - claims["iat"] == days * 86400
    refreshed = await ledger.http.post(f"{AUTH}/refresh", json={"refresh_token": credentials["refresh_token"]})
    assert refreshed.status_code == 200
    assert credentials["access_token"] != refreshed.json()["access_token"]
    for token in (credentials["access_token"], credentials["refresh_token"] + "invalid"):
        rejected = await ledger.http.post(f"{AUTH}/refresh", json={"refresh_token": token})
        assert rejected.status_code == 401
    wrong_kind = await ledger.http.get(f"{AUTH}/me", headers={"Authorization": "Bearer " + credentials["refresh_token"]})
    assert wrong_kind.status_code == 401
    me = await ledger.http.get(f"{AUTH}/me", headers=ledger.auth_a)
    check_schema(document, f"{AUTH}/me", "get", 200, me.json())
    assert {member["id"] for member in me.json()["space_members"]} == {ledger.user_a, ledger.user_b}
    assert me.headers["cache-control"] == "no-store"


async def test_shared_crud_search_pagination_and_categories(ledger):
    categories = await ledger.http.get(f"{LEDGER}/categories", headers=ledger.auth_a)
    assert len(categories.json()) == 12 and all(category["is_system"] for category in categories.json())
    new_category = {"name": "园艺", "direction": "expense", "color": "#006600"}
    created_category = await ledger.http.post(f"{LEDGER}/categories", headers=ledger.auth_b, json=new_category)
    assert created_category.status_code == 201, created_category.text
    category_id = created_category.json()["id"]
    assert created_category.json()["is_system"] is False
    duplicate = await ledger.http.post(f"{LEDGER}/categories", headers=ledger.auth_a, json=new_category)
    assert duplicate.status_code == 409
    payload = {"amount_cents": 1350, "direction": "expense", "merchant": "花市", "note": "含 10% 优惠",
               "category_id": category_id, "occurred_at": "2026-11-24T16:00:00Z"}
    transaction = await ledger.http.post(f"{LEDGER}/transactions", headers=ledger.auth_a, json=payload)
    assert transaction.status_code == 201, transaction.text
    created = transaction.json()
    assert created["account_name"] == "现金" and created["is_manual"] and created["category_name"] == "园艺"
    assert created["classify_source"] == "manual"
    wrong_category = await ledger.http.post(f"{LEDGER}/transactions", headers=ledger.auth_a,
                                            json={**payload, "direction": "income"})
    assert wrong_category.status_code == 422
    for invalid_amount in (True, "10", 1.2, 0, 2**63):
        invalid = await ledger.http.post(f"{LEDGER}/transactions", headers=ledger.auth_a,
                                         json={**payload, "amount_cents": invalid_amount})
        assert invalid.status_code == 422

    params = {**DAY, "user_id": ledger.user_a, "category_id": category_id, "keyword": "%", "page_size": 1, "direction": "expense"}
    reader = await ledger.http.get(f"{LEDGER}/transactions", headers=ledger.auth_b, params=params)
    assert reader.json() == {"items": [created], "total": 1, "page": 1, "page_size": 1}
    page2 = await ledger.http.get(f"{LEDGER}/transactions", headers=ledger.auth_b, params={**params, "page": 2})
    assert page2.json()["items"] == [] and page2.json()["total"] == 1
    assert (await ledger.http.get(f"{LEDGER}/transactions", headers=ledger.auth_b, params={"page_size": 201})).status_code == 422

    path = f"{LEDGER}/transactions/{created['id']}"
    edited = await ledger.http.patch(path, headers=ledger.auth_b, json={"direction": "income", "account_name": None,
                                         "merchant": None, "is_ignored": True, "amount_cents": 2000})
    assert edited.status_code == 200, edited.text
    transaction = edited.json()
    assert transaction["category_id"] is None and transaction["account_name"] is None
    assert transaction["merchant"] is None and transaction["is_ignored"] and transaction["amount_cents"] == 2000
    assert (await ledger.http.patch(path, headers=ledger.auth_a, json={"amount_cents": None})).status_code == 422
    assert (await ledger.http.patch(f"{LEDGER}/transactions/{uuid4()}", headers=ledger.auth_a, json={})).status_code == 404
    hidden = await ledger.http.get(f"{LEDGER}/transactions", headers=ledger.auth_b)
    visible = await ledger.http.get(f"{LEDGER}/transactions", params={"include_ignored": True}, headers=ledger.auth_b)
    assert hidden.json()["total"] == 0 and visible.json()["total"] == 1


async def test_summary_trend_and_excel_export(ledger, sample_events):
    ignored_id = None
    for sample in sample_events:
        response = await post_event(ledger, sample["payload"])
        if sample["case_name"] == "abc_sms_expense":
            ignored_id = response["transaction"]["id"]
    ignored = await ledger.http.patch(f"{LEDGER}/transactions/{ignored_id}", headers=ledger.auth_a, json={"is_ignored": True})
    assert ignored.status_code == 200
    created = await ledger.http.post(f"{LEDGER}/transactions", headers=ledger.auth_b, json={
        "amount_cents": 700, "direction": "expense", "merchant": "现金早餐", "note": "=1+1",
        "occurred_at": "2026-11-24T16:10:00Z",
    })
    assert created.status_code == 201
    summary = await ledger.http.get(f"{LEDGER}/stats/summary", headers=ledger.auth_a, params=DAY)
    assert summary.status_code == 200, summary.text
    body = summary.json()
    assert body["total_expense_cents"] == 19850 == sum(member["expense_cents"] for member in body["by_member"])
    assert body["total_income_cents"] == 850000 == sum(member["income_cents"] for member in body["by_member"])
    assert body["net_cents"] == 830150 and body["transaction_count"] == 5
    assert sum(category["expense_cents"] for category in body["by_category"]) == 19850
    assert abs(sum(category["ratio"] for category in body["by_category"]) - 1) < 1e-9
    member = await ledger.http.get(f"{LEDGER}/stats/summary", headers=ledger.auth_a, params={**DAY, "user_id": ledger.user_b})
    assert member.json()["total_expense_cents"] == 700
    assert len(member.json()["by_member"]) == 1

    params = {**DAY, "granularity": "day", "start_date": "2026-11-24"}
    trend = await ledger.http.get(f"{LEDGER}/stats/trend", headers=ledger.auth_a, params=params)
    assert trend.status_code == 200, trend.text
    assert trend.json()["points"] == [
        {"period": "2026-11-24", "expense_cents": 0, "income_cents": 0},
        {"period": "2026-11-25", "expense_cents": 19850, "income_cents": 850000},
    ]
    month = await ledger.http.get(f"{LEDGER}/stats/trend", headers=ledger.auth_b, params={**DAY, "granularity": "month"})
    assert month.json()["points"] == [{"period": "2026-11", "expense_cents": 19850, "income_cents": 850000}]

    exported = await ledger.http.get(f"{LEDGER}/export.csv", headers=ledger.auth_b, params=DAY)
    assert exported.status_code == 200, exported.text
    assert exported.content.startswith(b"\xef\xbb\xbf")
    assert exported.headers["content-type"] == "text/csv; charset=utf-8"
    assert "attachment" in exported.headers["content-disposition"]
    rows = list(csv.DictReader(io.StringIO(exported.content.decode("utf-8-sig"))))
    assert len(rows) == 6
    assert any(row["merchant"] == "瑞幸咖啡" and row["card_last4"] == "4321" for row in rows)
    assert any(row["direction"] == "transfer" for row in rows)
    assert any(row["merchant"] == "现金早餐" and row["note"] == "'=1+1" for row in rows)
    assert not any(row["amount_cents"] == "6500" for row in rows)


async def test_summary_and_csv_label_uncategorized_transactions(ledger, sample_events):
    wallet = sample_events[0]["payload"]
    for text in ("微信支付：已支付¥8.00", "微信支付：收款到账¥15"):
        await post_event(ledger, {**wallet, "client_event_id": str(uuid4()), "raw_text": text})
    await post_event(ledger, wallet)

    summary = await ledger.http.get(f"{LEDGER}/stats/summary", headers=ledger.auth_a, params=DAY)
    assert summary.status_code == 200
    by_category = {category["category_name"]: category for category in summary.json()["by_category"]}
    assert by_category["未标注"]["category_id"] is None
    assert by_category["未标注"]["expense_cents"] == 800
    assert by_category["未标注"]["count"] == 1
    assert by_category["餐饮"]["category_id"] is not None

    exported = await ledger.http.get(f"{LEDGER}/export.csv", headers=ledger.auth_a, params=DAY)
    assert exported.status_code == 200
    rows = csv.DictReader(io.StringIO(exported.content.decode("utf-8-sig")))
    assert {row["amount_cents"]: row["category_name"] for row in rows} == {
        "800": "未标注", "1500": "未标注", "3850": "餐饮",
    }


async def test_delete_transaction_retains_raw_events(ledger, sample_events):
    original, duplicate = [await post_event(ledger, sample["payload"]) for sample in sample_events[:2]]
    transaction_id = UUID(original["transaction"]["id"])
    assert duplicate["transaction"]["id"] == str(transaction_id)
    path = f"{LEDGER}/transactions/{transaction_id}"

    assert (await ledger.http.delete(path)).status_code == 401
    async with ledger.sessions() as session:
        transaction = await session.get_one(Transaction, transaction_id)
        transaction.visibility = "private"
        await session.commit()
    assert (await ledger.http.delete(path, headers=ledger.auth_b)).status_code == 404

    async with ledger.sessions() as session:
        transaction = await session.get_one(Transaction, transaction_id)
        transaction.visibility = "shared"
        member = await session.get_one(User, UUID(ledger.user_b))
        original_space = member.space_id
        other_space = Space(name="另一个空间")
        session.add(other_space)
        await session.flush()
        member.space_id = other_space.id
        await session.commit()
    assert (await ledger.http.delete(path, headers=ledger.auth_b)).status_code == 404

    async with ledger.sessions() as session:
        member = await session.get_one(User, UUID(ledger.user_b))
        member.space_id = original_space
        await session.commit()
    deleted = await ledger.http.delete(path, headers=ledger.auth_b)
    assert deleted.status_code == 204 and deleted.content == b""
    assert (await ledger.http.delete(path, headers=ledger.auth_a)).status_code == 404

    async with ledger.sessions() as session:
        assert await session.get(Transaction, transaction_id) is None
        raw_events = {str(event.id): event for event in await session.scalars(select(RawEvent))}
        assert raw_events.keys() == {original["raw_event_id"], duplicate["raw_event_id"]}
        for result, sample in zip((original, duplicate), sample_events[:2], strict=True):
            event = raw_events[result["raw_event_id"]]
            assert event.transaction_id is None
            assert event.raw_text == sample["payload"]["raw_text"]
            assert event.parse_status == result["parse_status"]
    retry = await post_event(ledger, sample_events[0]["payload"])
    assert retry["raw_event_id"] == original["raw_event_id"] and retry["transaction"] is None


async def test_delete_cors_preflight(ledger):
    origin = "https://web.example"
    settings = ledger.settings.model_copy(update={"cors_origins": [origin]})
    async with AsyncClient(transport=ASGITransport(app=create_app(settings)), base_url="http://testserver") as client:
        response = await client.options(f"{LEDGER}/transactions/{uuid4()}", headers={
            "Origin": origin, "Access-Control-Request-Method": "DELETE",
            "Access-Control-Request-Headers": "Authorization",
        })
    assert response.status_code == 200
    assert response.headers["access-control-allow-origin"] == origin
    assert set(response.headers["access-control-allow-methods"].split(", ")) == {"GET", "POST", "PATCH", "DELETE", "PUT"}

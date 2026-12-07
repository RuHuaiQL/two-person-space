import asyncio
import json
from datetime import UTC, datetime, timedelta
from hashlib import sha256
from types import SimpleNamespace
from uuid import UUID

import httpx
from pydantic import SecretStr
from sqlalchemy import func, select

from app.models import MusicFilterCache, MusicPlayHistory, MusicPresence, Space, User
from app.services import music
from test_api import check_schema

MUSIC = "/api/v1/music"
NOW_PLAYING = f"{MUSIC}/now-playing"
HISTORY = f"{MUSIC}/history"
SETTINGS = f"{MUSIC}/settings"
CAPTURED_AT = datetime.fromisoformat("2026-12-04T10:00:00+08:00")
TRACK = {
    "status": "playing", "track_title": "Blue Sky", "artist": "Singer", "album": "Album",
    "source_app": "netease", "source_package": "com.netease.cloudmusic", "duration_ms": 210000,
    "position_ms": 1000, "artwork_url": "https://music.example/cover.jpg", "device_name": "OPPO",
    "captured_at": CAPTURED_AT.isoformat(),
}


async def report(ledger, *, headers=None, **changes):
    response = await ledger.http.put(NOW_PLAYING, headers=headers or ledger.auth_a, json={**TRACK, **changes})
    assert response.status_code == 200, response.text
    return response.json()


async def get_history(ledger, *, headers=None, **params):
    response = await ledger.http.get(HISTORY, headers=headers or ledger.auth_a, params=params)
    assert response.status_code == 200, response.text
    return response.json()


async def get_presence(ledger, headers=None):
    response = await ledger.http.get(NOW_PLAYING, headers=headers or ledger.auth_a)
    assert response.status_code == 200, response.text
    return response.json()


async def test_trusted_reports_and_history_window(ledger):
    first = await report(ledger)
    assert first["accepted"] and first["recorded_history"] and first["filter_decision"] == "trusted"
    assert first["presence"]["source_app"] == "netease"
    assert first["presence"]["artwork_url"] == TRACK["artwork_url"]
    paused = await report(ledger, status="paused")
    assert paused["accepted"] and paused["presence"]["status"] == "paused" and not paused["recorded_history"]
    repeat = await report(
        ledger, track_title=" Ｂｌｕｅ   SKY ", artist=" singer ", source_package="COM.NETEASE.CLOUDMUSIC",
        captured_at=(CAPTURED_AT + timedelta(minutes=10)).isoformat(),
    )
    assert repeat["accepted"] and not repeat["recorded_history"]
    later = await report(ledger, captured_at=(CAPTURED_AT + timedelta(minutes=10, seconds=1)).isoformat())
    assert later["recorded_history"]
    kugou = await report(
        ledger, source_app="kugou", source_package="com.kugou.android",
        captured_at=(CAPTURED_AT + timedelta(minutes=11)).isoformat(),
    )
    assert kugou["recorded_history"] and kugou["presence"]["source_app"] == "kugou"
    first_page = await get_history(ledger, headers=ledger.auth_b, page_size=1)
    assert first_page["total"] == 3 and len(first_page["items"]) == 1
    assert first_page["items"][0]["source_app"] == "kugou"
    assert first_page["items"][0]["user_id"] == ledger.user_a
    assert first_page["items"][0]["user_display_name"] == "小甲"
    next_page = await get_history(ledger, page=2, page_size=1)
    assert next_page["items"][0]["source_app"] == "netease"
    assert (await get_history(ledger, page=5, page_size=1))["items"] == []


async def test_idle_retains_last_track_and_artwork_scheme_is_sanitized(ledger):
    playing = await report(ledger, artwork_url="content://local/secret")
    assert playing["presence"]["artwork_url"] is None
    stopped_at = (CAPTURED_AT + timedelta(seconds=3)).isoformat()
    idle = await report(
        ledger, status="idle", track_title="  ", artist=None, source_app=None,
        position_ms=5000, device_name="荣耀", captured_at=stopped_at,
        artwork_url="https://music.example/different.jpg", filter_hint="gray_zone",
    )
    assert idle["accepted"] and idle["filter_decision"] == "idle" and not idle["recorded_history"]
    state = idle["presence"]
    assert state["status"] == "idle" and not state["is_stale"]
    assert state["position_ms"] == 5000 and state["device_name"] == "荣耀"
    assert datetime.fromisoformat(state["captured_at"]) == datetime.fromisoformat(stopped_at)
    for field in ("track_title", "artist", "album", "source_app", "source_package", "duration_ms", "artwork_url"):
        assert state[field] == playing["presence"][field]
    history = await get_history(ledger)
    assert history["total"] == 1 and history["items"][0]["artwork_url"] is None


async def test_presence_defaults_and_music_privacy(ledger):
    default_list = await get_presence(ledger)
    assert {item["user_id"] for item in default_list["items"]} == {ledger.user_a, ledger.user_b}
    assert all(item["status"] == "idle" and item["share_now_playing"] and item["share_history"]
               and item["visible"] and item["updated_at"] is None for item in default_list["items"])
    settings = await ledger.http.get(SETTINGS, headers=ledger.auth_a)
    assert settings.status_code == 200
    assert settings.json()["share_now_playing"] and settings.json()["share_history"]
    async with ledger.sessions() as session:
        assert await session.get(MusicPresence, UUID(ledger.user_a)) is not None

    patch = await ledger.http.patch(SETTINGS, headers=ledger.auth_a, json={"share_now_playing": False})
    assert patch.status_code == 200 and patch.json()["share_now_playing"] is False and patch.json()["share_history"]
    patch = await ledger.http.patch(SETTINGS, headers=ledger.auth_a, json={"share_history": False})
    assert patch.status_code == 200 and not patch.json()["share_now_playing"] and not patch.json()["share_history"]
    own_report = (await report(ledger))["presence"]
    assert own_report["visible"] and not own_report["share_now_playing"] and not own_report["share_history"]
    assert own_report["track_title"] == TRACK["track_title"]
    await report(ledger, headers=ledger.auth_b, track_title="Other track")

    other_view = (await get_presence(ledger, ledger.auth_b))["items"]
    hidden = next(item for item in other_view if item["user_id"] == ledger.user_a)
    assert not hidden["visible"] and hidden["status"] == "hidden" and not hidden["is_stale"]
    for field in ("track_title", "artist", "album", "source_app", "source_package", "duration_ms", "position_ms",
                  "artwork_url", "device_name", "captured_at", "updated_at"):
        assert hidden[field] is None
    own_view = (await get_presence(ledger))["items"]
    assert next(item for item in own_view if item["is_self"])["track_title"] == TRACK["track_title"]

    explicit = await get_history(ledger, headers=ledger.auth_b, user_id=ledger.user_a)
    assert explicit == {"items": [], "total": 0, "page": 1, "page_size": 20, "hidden_by_privacy": True}
    combined = await get_history(ledger, headers=ledger.auth_b)
    assert not combined["hidden_by_privacy"] and combined["total"] == 1
    assert combined["items"][0]["user_id"] == ledger.user_b
    own = await get_history(ledger, user_id=ledger.user_a)
    assert own["total"] == 1 and not own["hidden_by_privacy"]
    assert (await get_history(ledger))["total"] == 2


async def test_music_space_scope_and_contract_validation(ledger):
    async with ledger.sessions.begin() as session:
        space = Space(name="Other space")
        session.add(space)
        await session.flush()
        member = User(space_id=space.id, username="outsider", display_name="Outsider", password_hash="unused")
        session.add(member)
        await session.flush()
        other_id = str(member.id)
        session.add(MusicPlayHistory(space_id=space.id, user_id=member.id, track_title="Private", started_at=CAPTURED_AT))
    response = await ledger.http.get(HISTORY, headers=ledger.auth_a, params={"user_id": other_id})
    assert response.status_code == 404
    document = (await ledger.http.get("/api/openapi.json")).json()
    check_schema(document, NOW_PLAYING, "put", 200, await report(ledger))
    check_schema(document, NOW_PLAYING, "get", 200, await get_presence(ledger))
    history = await get_history(ledger)
    assert history["total"] == 1
    check_schema(document, HISTORY, "get", 200, history)
    settings = await ledger.http.get(SETTINGS, headers=ledger.auth_a)
    check_schema(document, SETTINGS, "get", 200, settings.json())
    assert (await ledger.http.get(NOW_PLAYING)).status_code == 401
    for changes in ({"track_title": " "}, {"status": "paused", "track_title": None}, {"status": "hidden"},
                    {"duration_ms": -1}, {"position_ms": True}, {"captured_at": "2026-12-04T10:00:00"}):
        response = await ledger.http.put(NOW_PLAYING, headers=ledger.auth_a, json={**TRACK, **changes})
        assert response.status_code == 422
    assert (await ledger.http.get(HISTORY, headers=ledger.auth_a, params={"page_size": 101})).status_code == 422
    invalid = await ledger.http.patch(SETTINGS, headers=ledger.auth_a, json={"share_history": None})
    assert invalid.status_code == 422


async def test_gray_zone_keeps_previous_presence_and_caches_llm_results(ledger, monkeypatch):
    gray = {"filter_hint": "gray_zone", "source_app": "bilibili", "source_package": "tv.danmaku.bili"}
    playing = await report(ledger)
    ignored = await report(ledger, **gray, track_title="Cover Live")
    assert not ignored["accepted"] and ignored["filter_decision"] == "ignored_no_llm"
    assert not ignored["recorded_history"] and ignored["presence"] == playing["presence"]
    ledger.settings.llm_api_key = SecretStr("test-music-key")
    calls = []

    def mocked_completion(request):
        payload = json.loads(request.content)
        data = json.loads(payload["messages"][1]["content"])
        calls.append(data)
        title = data["title"]
        if title == "Timeout":
            raise httpx.ReadTimeout("test timeout")
        category = "music" if title == "Cover Live" else "gaming"
        content = "not json" if title == "Malformed" else json.dumps({"category": category, "is_music": True})
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    monkeypatch.setattr(music, "httpx", SimpleNamespace(
        AsyncClient=lambda **kwargs: httpx.AsyncClient(transport=httpx.MockTransport(mocked_completion), **kwargs),
        HTTPError=httpx.HTTPError,
    ))
    allowed = await report(ledger, **gray, track_title="Cover Live")
    assert allowed["accepted"] and allowed["recorded_history"] and allowed["filter_decision"] == "llm_music"
    cached = await report(ledger, **gray, track_title="ＣＯＶＥＲ   live", artist=" singer ")
    assert cached["accepted"] and not cached["recorded_history"] and cached["filter_decision"] == "cache_music"
    denied = await report(ledger, **gray, track_title="Game Review")
    assert not denied["accepted"] and not denied["recorded_history"] and denied["filter_decision"] == "llm_non_music"
    assert denied["presence"] == cached["presence"]
    cached_denial = await report(ledger, **gray, track_title=" Game Review ")
    assert cached_denial["filter_decision"] == "cache_non_music" and cached_denial["presence"] == cached["presence"]
    for failed_title in ("Timeout", "Malformed"):
        failed = await report(ledger, **gray, track_title=failed_title)
        assert not failed["accepted"] and not failed["recorded_history"]
        assert failed["filter_decision"] == "ignored_no_llm" and failed["presence"] == cached["presence"]
    assert calls == [{"title": title, "artist": "Singer", "duration_sec": 210}
                     for title in ("Cover Live", "Game Review", "Timeout", "Malformed")]
    async with ledger.sessions() as session:
        decisions = {row.cache_key: row.is_music for row in await session.scalars(select(MusicFilterCache))}
        assert decisions == {
            sha256(f"tv.danmaku.bili|{title}|singer".encode()).hexdigest(): is_music
            for title, is_music in (("cover live", True), ("game review", False))
        }
    assert (await get_history(ledger))["total"] == 2


async def test_concurrent_gray_reports_share_cache_and_one_history_entry(ledger, monkeypatch):
    ledger.settings.llm_api_key = SecretStr("test-music-key")
    calls = []

    async def classify(payload, settings):
        calls.append(payload.track_title)
        await asyncio.sleep(0.05)
        return True

    monkeypatch.setattr(music, "classify_video", classify)
    results = await asyncio.gather(*(
        report(ledger, filter_hint="gray_zone", source_package="tv.danmaku.bili") for _ in range(3)
    ))
    assert calls == [TRACK["track_title"]]
    assert sorted(result["filter_decision"] for result in results) == ["cache_music", "cache_music", "llm_music"]
    assert sum(result["recorded_history"] for result in results) == 1
    async with ledger.sessions() as session:
        assert await session.scalar(select(func.count()).select_from(MusicPlayHistory)) == 1


async def test_staleness_uses_position_and_duration_and_excludes_paused(ledger, monkeypatch):
    now = datetime(2026, 12, 4, 8, tzinfo=UTC)

    class FixedDatetime(datetime):
        @classmethod
        def now(cls, tz):
            return now.astimezone(tz)

    monkeypatch.setattr(music, "datetime", FixedDatetime)
    await report(ledger, duration_ms=3600000, position_ms=3000000)
    await report(ledger, headers=ledger.auth_b, duration_ms=None)
    async with ledger.sessions.begin() as session:
        first = await session.get_one(MusicPresence, UUID(ledger.user_a))
        second = await session.get_one(MusicPresence, UUID(ledger.user_b))
        first.updated_at = now - timedelta(seconds=720)
        second.updated_at = now - timedelta(seconds=901)
    state = await get_presence(ledger)
    assert datetime.fromisoformat(state["server_time"]) == now
    entries = {item["user_id"]: item for item in state["items"]}
    assert not entries[ledger.user_a]["is_stale"] and entries[ledger.user_b]["is_stale"]
    async with ledger.sessions.begin() as session:
        first = await session.get_one(MusicPresence, UUID(ledger.user_a))
        second = await session.get_one(MusicPresence, UUID(ledger.user_b))
        first.updated_at -= timedelta(seconds=1)
        second.status = "paused"
    entries = {item["user_id"]: item for item in (await get_presence(ledger))["items"]}
    assert entries[ledger.user_a]["is_stale"] and not entries[ledger.user_b]["is_stale"]

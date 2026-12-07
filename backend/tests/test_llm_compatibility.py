import json
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock
from uuid import uuid4

import httpx
import pytest

from app.core.config import Settings
from app.schemas.music import MusicNowPlayingUpsert
from app.services import categorizer, music


@pytest.fixture
def mock_completion(monkeypatch):
    def mock(module, content, timeout):
        requests = []

        def complete(request):
            assert request.url.path == "/v4/chat/completions"
            assert request.extensions["timeout"] == dict.fromkeys(("connect", "read", "write", "pool"), timeout)
            requests.append(json.loads(request.content))
            return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

        monkeypatch.setattr(module, "httpx", SimpleNamespace(
            AsyncClient=lambda **kwargs: httpx.AsyncClient(transport=httpx.MockTransport(complete), **kwargs),
            HTTPError=httpx.HTTPError,
        ))
        return requests

    return mock


@pytest.fixture(params=["vendor/GLM-4.7-FLASH", "glm-4.5-air", "gpt-4o-mini"])
def model_settings(request):
    return Settings(_env_file=None, jwt_secret="test-jwt-secret-for-llm-compatibility",
                    llm_model=request.param, llm_api_key="test-llm-key", llm_base_url="https://llm.example/v4/")


def assert_thinking(request, model):
    assert request["model"] == model
    if model == "gpt-4o-mini":
        assert "thinking" not in request
    else:
        assert request["thinking"] == {"type": "disabled"}


async def test_categorizer_glm_request_and_quoted_label(model_settings, mock_completion):
    requests = mock_completion(categorizer, " \n“ '餐饮' ” \t", timeout=8)
    category_id = uuid4()
    request = categorizer.ClassificationRequest(
        transaction_id=uuid4(), space_id=uuid4(), original_merchant="店铺", merchant="店铺",
        amount_cents=1234, direction="expense", categories={"餐饮": category_id},
    )
    session = SimpleNamespace(execute=AsyncMock())

    @asynccontextmanager
    async def begin():
        yield session

    await categorizer.classify_with_ai(SimpleNamespace(begin=begin), model_settings, request)

    completion, = requests
    assert_thinking(completion, model_settings.llm_model)
    assert completion["temperature"] == 0
    session.execute.assert_awaited_once()
    update = session.execute.await_args.args[0].compile()
    assert update.params["category_id"] == category_id
    assert update.params["classify_source"] == "ai"


@pytest.mark.parametrize(("content", "expected"), [
    (' \n```JSON\n{"category": "music", "is_music": true}\n```\t ', True),
    ('{"category": "music", "is_music": false}', False),
    ('{"category": "music", "is_music": "true"}', False),
    ('{"category": "music"}', False),
    ('{"category": "gaming", "is_music": true}', False),
    ('{"category": "other", "is_music": false}', False),
    ('{"category": null, "is_music": true}', False),
    (' \n```JSON\n{"is_music": true}\n```\t ', True),
    ('```\n{"is_music": false}\n```', False),
    (' \t{"is_music": true}\n ', True),
    ('{"is_music": 1}', None),
])
async def test_music_glm_request_and_json_response(model_settings, mock_completion, content, expected):
    requests = mock_completion(music, content, timeout=6)
    payload = MusicNowPlayingUpsert(
        status="playing", track_title="Cover", artist="Singer", filter_hint="gray_zone",
        captured_at="2026-12-07T09:00:00+08:00", duration_ms=210500,
    )
    assert await music.classify_video(payload, model_settings) is expected

    completion, = requests
    assert_thinking(completion, model_settings.llm_model)
    assert completion["temperature"] == 0.05
    assert json.loads(completion["messages"][1]["content"]) == {
        "title": "Cover", "artist": "Singer", "duration_sec": 210,
    }

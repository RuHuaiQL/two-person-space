import json
import os
from dataclasses import dataclass
from uuid import uuid4

import pytest
from alembic import command
from alembic.config import Config
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text
from sqlalchemy.engine import make_url
from sqlalchemy.ext.asyncio import create_async_engine
from sqlalchemy.pool import NullPool

from app.bootstrap import bootstrap_members
from app.core.config import BACKEND_DIR, SPEC_DIR, Settings
from app.core.database import database
from app.main import create_app

PASSWORD_A = "test-password-for-a"
PASSWORD_B = "test-password-for-b"


@dataclass
class LedgerClient:
    http: AsyncClient
    settings: Settings
    sessions: object
    auth_a: dict[str, str]
    auth_b: dict[str, str]
    user_a: str
    user_b: str


@pytest.fixture
def sample_events():
    return json.loads((SPEC_DIR / "tests" / "sample_events.json").read_text(encoding="utf-8"))


@pytest.fixture
async def test_database_url():
    dsn = os.environ.get("TEST_DATABASE_URL")
    if not dsn:
        pytest.fail("Set TEST_DATABASE_URL to a PostgreSQL 16 role that can create temporary databases")
    url = make_url(dsn)
    name = f"duoledger_test_{uuid4().hex}"
    admin = create_async_engine(url, isolation_level="AUTOCOMMIT", poolclass=NullPool)
    created = False
    try:
        async with admin.connect() as connection:
            version = await connection.scalar(text("SHOW server_version_num"))
            assert int(version) // 10000 == 16, f"Expected PostgreSQL 16, got {version}"
            await connection.execute(text(f'CREATE DATABASE "{name}"'))
            created = True
        yield url.set(database=name).render_as_string(hide_password=False)
    finally:
        if created:
            async with admin.connect() as connection:
                await connection.execute(text(f'DROP DATABASE "{name}" WITH (FORCE)'))
        await admin.dispose()


@pytest.fixture
async def ledger(test_database_url):
    settings = Settings(
        _env_file=None, database_url=test_database_url, jwt_secret="test-jwt-secret-for-duoledger-integration-only",
        member_a_username="user_a", member_b_username="user_b", member_a_display_name="小甲", member_b_display_name="小乙",
        member_a_password=PASSWORD_A, member_b_password=PASSWORD_B, llm_api_key="", cors_origins=[],
    )
    engine, sessions = database(settings)

    def migrate(connection):
        config = Config(str(BACKEND_DIR / "alembic.ini"))
        config.attributes["connection"] = connection
        command.upgrade(config, "head")
        command.check(config)

    try:
        async with engine.connect() as connection:
            await connection.run_sync(migrate)
        async with sessions() as session:
            await bootstrap_members(session, settings)
            await bootstrap_members(session, settings)
        app = create_app(settings)
        async with app.router.lifespan_context(app):
            async with AsyncClient(transport=ASGITransport(app=app), base_url="http://testserver") as client:
                tokens = []
                for username, password in (("user_a", PASSWORD_A), ("user_b", PASSWORD_B)):
                    response = await client.post("/api/v1/auth/login", json={"username": username, "password": password})
                    assert response.status_code == 200, response.text
                    tokens.append(response.json())
                a, b = tokens
                yield LedgerClient(client, settings, sessions,
                                   {"Authorization": "Bearer " + a["access_token"]},
                                   {"Authorization": "Bearer " + b["access_token"]}, a["user"]["id"], b["user"]["id"])
    finally:
        await engine.dispose()

import asyncio

from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncSession
from starlette.concurrency import run_in_threadpool

from app.core.config import Settings
from app.core.database import database
from app.core.security import password_hasher
from app.models import Space, User


async def bootstrap_members(session: AsyncSession, settings: Settings) -> None:
    members = (
        (settings.member_a_username, settings.member_a_display_name, settings.member_a_password),
        (settings.member_b_username, settings.member_b_display_name, settings.member_b_password),
    )
    names = {member[0] for member in members}
    if len(names) != 2:
        raise ValueError("The two bootstrap usernames must be different")

    async with session.begin():
        await session.execute(text("SELECT pg_advisory_xact_lock(7240112601)"))
        spaces = (await session.scalars(select(Space))).all()
        if len(spaces) != 1:
            raise ValueError("Bootstrap requires the single space seeded by Alembic")
        space = spaces[0]
        established = {user.username: user for user in (await session.scalars(select(User))).all()}
        if established.keys() - names:
            raise ValueError("Bootstrap usernames differ from the initialized accounts")

        for username, display_name, password in members:
            if username in established:
                continue
            if password is None or len(password.get_secret_value()) < 12:
                raise ValueError(f"Set a bootstrap password of at least 12 characters for {username}")
            password_hash = await run_in_threadpool(password_hasher.hash, password.get_secret_value())
            session.add(User(space_id=space.id, username=username, display_name=display_name,
                             password_hash=password_hash))


async def main() -> None:
    settings = Settings()
    engine, sessions = database(settings)
    try:
        async with sessions() as session:
            await bootstrap_members(session, settings)
    finally:
        await engine.dispose()


if __name__ == "__main__":
    asyncio.run(main())

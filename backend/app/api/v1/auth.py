from fastapi import APIRouter
from sqlalchemy import select
from starlette.concurrency import run_in_threadpool

from app.api.dependencies import AppSettings, CurrentUser, Session, active_user
from app.core.security import token_response, token_subject, unauthorized, verify_password
from app.models import User
from app.schemas import LoginRequest, MeResponse, RefreshRequest, TokenResponse, UserProfile

router = APIRouter(prefix="/auth", tags=["Auth"])


@router.post("/login")
async def login(payload: LoginRequest, session: Session, settings: AppSettings) -> TokenResponse:
    user = await session.scalar(select(User).where(User.username == payload.username))
    # Password verification does not need to keep a connection checked out.
    if user is not None:
        session.expunge(user)
    await session.rollback()
    valid = await run_in_threadpool(verify_password, payload.password, user.password_hash if user else None)
    if not valid or user is None or not user.is_active:
        raise unauthorized()
    return token_response(user, settings)


@router.post("/refresh")
async def refresh(payload: RefreshRequest, session: Session, settings: AppSettings) -> TokenResponse:
    user = await active_user(session, token_subject(payload.refresh_token, "refresh", settings))
    return token_response(user, settings)


@router.get("/me")
async def me(session: Session, user: CurrentUser) -> MeResponse:
    members = await session.scalars(select(User).where(User.space_id == user.space_id).order_by(User.username))
    return MeResponse(user=UserProfile.model_validate(user),
                      space_members=[UserProfile.model_validate(member) for member in members])

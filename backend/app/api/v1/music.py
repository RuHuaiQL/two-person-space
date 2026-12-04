from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Query

from app.api.dependencies import AppSettings, CurrentUser, Session
from app.schemas.music import (
    MusicHistoryList, MusicNowPlayingList, MusicNowPlayingReportResult, MusicNowPlayingUpsert,
    MusicSettings, MusicSettingsPatch,
)
from app.services import music

router = APIRouter(prefix="/music", tags=["Music"])


@router.put("/now-playing")
async def put_now_playing(
    payload: MusicNowPlayingUpsert, session: Session, user: CurrentUser, settings: AppSettings,
) -> MusicNowPlayingReportResult:
    return await music.report(session, user, payload, settings)


@router.get("/now-playing")
async def get_now_playing(session: Session, user: CurrentUser) -> MusicNowPlayingList:
    return await music.now_playing(session, user)


@router.get("/history")
async def get_history(
    session: Session, user: CurrentUser, user_id: UUID | None = None,
    page: Annotated[int, Query(ge=1)] = 1, page_size: Annotated[int, Query(ge=1, le=100)] = 20,
) -> MusicHistoryList:
    return await music.history(session, user, user_id, page, page_size)


@router.get("/settings")
async def get_settings(session: Session, user: CurrentUser) -> MusicSettings:
    return await music.privacy_settings(session, user)


@router.patch("/settings")
async def patch_settings(payload: MusicSettingsPatch, session: Session, user: CurrentUser) -> MusicSettings:
    return await music.privacy_settings(session, user, payload)

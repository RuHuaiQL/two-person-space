from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, StrictBool, field_validator, model_validator

from app.schemas import MAX_BIGINT, AccountName, Text, Timestamp

PlaybackStatus = Literal["playing", "paused", "idle"]
FilterDecision = Literal["trusted", "cache_music", "cache_non_music", "llm_music", "llm_non_music", "ignored_no_llm", "idle"]
Milliseconds = Annotated[int, Field(strict=True, ge=0, le=MAX_BIGINT)]


class MusicTrack(BaseModel):
    track_title: Text | None = Field(default=None, max_length=300)
    artist: Text | None = Field(default=None, max_length=200)
    album: Text | None = Field(default=None, max_length=200)
    source_app: Text | None = Field(default=None, max_length=64)
    source_package: Text | None = Field(default=None, max_length=128)
    duration_ms: Milliseconds | None = None
    artwork_url: Text | None = Field(default=None, max_length=1000)
    device_name: AccountName | None = None


class MusicNowPlayingUpsert(MusicTrack):
    status: PlaybackStatus
    position_ms: Milliseconds | None = None
    filter_hint: Literal["trusted", "gray_zone"] = "trusted"
    captured_at: Timestamp

    @field_validator("artwork_url")
    @classmethod
    def sanitize_artwork(cls, value: str | None) -> str | None:
        return value if value and value.startswith(("http://", "https://")) else None

    @model_validator(mode="after")
    def require_active_track(self):
        self.track_title = (self.track_title or "").strip() or None
        if self.status != "idle" and self.track_title is None:
            raise ValueError("track_title is required for playing or paused status")
        return self


class MusicMemberPresence(MusicTrack):
    user_id: UUID
    username: str
    display_name: str
    is_self: bool
    share_now_playing: bool
    share_history: bool
    visible: bool
    status: Literal["playing", "paused", "idle", "hidden"]
    is_stale: bool
    position_ms: int | None = None
    captured_at: AwareDatetime | None = None
    updated_at: AwareDatetime | None = None


class MusicNowPlayingReportResult(BaseModel):
    accepted: bool
    filter_decision: FilterDecision
    recorded_history: bool
    presence: MusicMemberPresence


class MusicNowPlayingList(BaseModel):
    server_time: AwareDatetime
    items: list[MusicMemberPresence]


class MusicHistoryItem(MusicTrack):
    id: UUID
    user_id: UUID
    user_display_name: str
    track_title: Text = Field(max_length=300)
    started_at: AwareDatetime


class MusicHistoryList(BaseModel):
    items: list[MusicHistoryItem]
    total: int
    page: int
    page_size: int
    hidden_by_privacy: bool


class MusicSettings(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    share_now_playing: bool
    share_history: bool
    updated_at: AwareDatetime | None = None


class MusicSettingsPatch(BaseModel):
    share_now_playing: StrictBool | None = None
    share_history: StrictBool | None = None

    @field_validator("share_now_playing", "share_history")
    @classmethod
    def require_non_null(cls, value: bool | None) -> bool:
        if value is None:
            raise ValueError("field cannot be null")
        return value

from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, BeforeValidator, ConfigDict, Field, StrictBool, field_validator

Direction = Literal["expense", "income", "transfer"]
SourceType = Literal["notification", "sms"]
ParseStatus = Literal["parsed", "merged", "ignored", "failed"]
Granularity = Literal["day", "month"]
MAX_BIGINT = 2**63 - 1
PositiveCents = Annotated[int, Field(strict=True, gt=0, le=MAX_BIGINT)]


def date_time_string(value):
    if not isinstance(value, (str, datetime)) or isinstance(value, str) and "T" not in value.upper():
        raise ValueError("expected a date-time string with a time zone")
    return value


def postgres_text(value):
    if isinstance(value, str) and ("\x00" in value or any(0xD800 <= ord(char) <= 0xDFFF for char in value)):
        raise ValueError("invalid Unicode character")
    return value


Timestamp = Annotated[AwareDatetime, BeforeValidator(date_time_string)]
Text = Annotated[str, BeforeValidator(postgres_text)]
Name120 = Annotated[Text, Field(max_length=120)]
AccountName = Annotated[Text, Field(max_length=80)]
Note = Annotated[Text, Field(max_length=500)]


class LoginRequest(BaseModel):
    username: Text
    password: Text = Field(json_schema_extra={"format": "password"})
    device_name: Text | None = None


class RefreshRequest(BaseModel):
    refresh_token: str


class UserProfile(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    username: str
    display_name: str
    space_id: UUID


class TokenResponse(BaseModel):
    access_token: str
    refresh_token: str
    token_type: Literal["bearer"] = "bearer"
    user: UserProfile


class MeResponse(BaseModel):
    user: UserProfile
    space_members: list[UserProfile]


class RawEventCreate(BaseModel):
    client_event_id: UUID
    source_type: SourceType
    package_name: Name120 | None = None
    sender: Name120 | None = None
    raw_text: Text
    captured_at: Timestamp


class EventBatch(BaseModel):
    events: list[RawEventCreate] = Field(max_length=100)


class TransactionCreate(BaseModel):
    amount_cents: PositiveCents
    direction: Direction
    category_id: UUID | None = None
    merchant: Name120 | None = None
    account_name: AccountName = "现金"
    note: Note | None = None
    occurred_at: Timestamp


class TransactionPatch(BaseModel):
    amount_cents: PositiveCents | None = None
    direction: Direction | None = None
    category_id: UUID | None = None
    merchant: Name120 | None = None
    account_name: AccountName | None = None
    note: Note | None = None
    is_ignored: StrictBool | None = None

    @field_validator("amount_cents", "direction", "is_ignored")
    @classmethod
    def require_non_null(cls, value):
        if value is None:
            raise ValueError("field cannot be null")
        return value


class TransactionResponse(BaseModel):
    id: UUID
    user_id: UUID
    user_display_name: str
    amount_cents: int
    currency: str
    direction: Direction
    category_id: UUID | None
    category_name: str | None
    merchant: str | None
    account_name: str | None
    card_last4: str | None
    source_channels: list[str]
    classify_source: Literal["rule", "ai", "manual"] | None
    note: str | None
    is_manual: bool
    is_ignored: bool
    occurred_at: AwareDatetime
    created_at: AwareDatetime


class TransactionList(BaseModel):
    items: list[TransactionResponse]
    total: int
    page: int
    page_size: int


class RawEventResult(BaseModel):
    client_event_id: UUID
    raw_event_id: UUID
    parse_status: ParseStatus
    transaction: TransactionResponse | None = None


class BatchResult(BaseModel):
    results: list[RawEventResult]


class CategoryCreate(BaseModel):
    name: Text = Field(max_length=40)
    direction: Direction
    icon: Text | None = Field(default=None, max_length=40)
    color: Text | None = Field(default=None, max_length=16)


class CategoryResponse(CategoryCreate):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    is_system: bool


class MemberStats(BaseModel):
    user_id: UUID
    display_name: str
    expense_cents: int = 0
    income_cents: int = 0
    count: int = 0


class CategoryStats(BaseModel):
    category_id: UUID | None
    category_name: str
    expense_cents: int = 0
    ratio: float = 0
    count: int = 0


class StatsSummary(BaseModel):
    total_expense_cents: int
    total_income_cents: int
    net_cents: int
    transaction_count: int
    by_member: list[MemberStats]
    by_category: list[CategoryStats]


class TrendPoint(BaseModel):
    period: str
    expense_cents: int = 0
    income_cents: int = 0


class TrendResponse(BaseModel):
    granularity: Granularity
    points: list[TrendPoint]

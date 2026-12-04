from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    BigInteger, Boolean, CheckConstraint, DateTime, ForeignKey, Index, String,
    Text, UniqueConstraint, func, text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class Identified:
    id: Mapped[UUID] = mapped_column(primary_key=True, server_default=func.gen_random_uuid())
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Space(Identified, Base):
    __tablename__ = "spaces"

    name: Mapped[str] = mapped_column(String(80), server_default="我们的账本")


class User(Identified, Base):
    __tablename__ = "users"

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id", ondelete="CASCADE"))
    username: Mapped[str] = mapped_column(String(40), unique=True)
    display_name: Mapped[str] = mapped_column(String(40))
    password_hash: Mapped[str] = mapped_column(String(255))
    device_brand: Mapped[str | None] = mapped_column(String(40))
    is_active: Mapped[bool] = mapped_column(Boolean, server_default=text("true"))


DIRECTION_CHECK = "direction IN ('expense', 'income', 'transfer')"


class Category(Identified, Base):
    __tablename__ = "categories"
    __table_args__ = (CheckConstraint(DIRECTION_CHECK), UniqueConstraint("space_id", "name", "direction"))

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id", ondelete="CASCADE"))
    name: Mapped[str] = mapped_column(String(40))
    direction: Mapped[str] = mapped_column(String(16))
    icon: Mapped[str | None] = mapped_column(String(40))
    color: Mapped[str | None] = mapped_column(String(16))
    is_system: Mapped[bool] = mapped_column(Boolean, server_default=text("false"))
    sort_order: Mapped[int] = mapped_column(server_default=text("100"))


class Transaction(Identified, Base):
    __tablename__ = "transactions"
    __table_args__ = (
        CheckConstraint("amount_cents > 0"),
        CheckConstraint(DIRECTION_CHECK),
        CheckConstraint("classify_source IN ('rule', 'ai', 'manual')"),
        CheckConstraint("visibility IN ('shared', 'private')"),
    )

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id", ondelete="CASCADE"))
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="RESTRICT"))
    amount_cents: Mapped[int] = mapped_column(BigInteger)
    currency: Mapped[str] = mapped_column(String(3), server_default="CNY")
    direction: Mapped[str] = mapped_column(String(16))
    category_id: Mapped[UUID | None] = mapped_column(ForeignKey("categories.id", ondelete="SET NULL"))
    merchant: Mapped[str | None] = mapped_column(String(120))
    account_name: Mapped[str | None] = mapped_column(String(80))
    card_last4: Mapped[str | None] = mapped_column(String(8))
    source_channels: Mapped[list[str]] = mapped_column(JSONB, server_default=text("'[]'::jsonb"))
    classify_source: Mapped[str | None] = mapped_column(String(16))
    visibility: Mapped[str] = mapped_column(String(16), server_default="shared")
    note: Mapped[str | None] = mapped_column(Text)
    is_manual: Mapped[bool] = mapped_column(Boolean, server_default=text("false"))
    is_ignored: Mapped[bool] = mapped_column(Boolean, server_default=text("false"))
    occurred_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


Index(
    "idx_tx_dedup_lookup", Transaction.user_id, Transaction.amount_cents,
    Transaction.direction, Transaction.occurred_at, postgresql_where=text("is_ignored = FALSE"),
)
Index("idx_tx_space_occurred", Transaction.space_id, Transaction.occurred_at.desc())
Index("idx_tx_space_user_occurred", Transaction.space_id, Transaction.user_id, Transaction.occurred_at.desc())
Index("idx_tx_category", Transaction.category_id)


class RawEvent(Identified, Base):
    __tablename__ = "raw_events"
    __table_args__ = (
        CheckConstraint("source_type IN ('notification', 'sms')"),
        CheckConstraint("parse_status IN ('parsed', 'merged', 'ignored', 'failed')"),
        UniqueConstraint("user_id", "client_event_id"),
    )

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id", ondelete="CASCADE"))
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="RESTRICT"))
    client_event_id: Mapped[UUID]
    source_type: Mapped[str] = mapped_column(String(16))
    source_channel: Mapped[str | None] = mapped_column(String(32))
    package_name: Mapped[str | None] = mapped_column(String(120))
    sender: Mapped[str | None] = mapped_column(String(120))
    raw_text: Mapped[str] = mapped_column(Text)
    parse_status: Mapped[str] = mapped_column(String(16))
    parse_error: Mapped[str | None] = mapped_column(Text)
    transaction_id: Mapped[UUID | None] = mapped_column(ForeignKey("transactions.id", ondelete="SET NULL"))
    captured_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


Index("idx_raw_events_tx", RawEvent.transaction_id)
Index("idx_raw_events_status", RawEvent.parse_status, RawEvent.created_at.desc())


class CategoryRule(Identified, Base):
    __tablename__ = "category_rules"
    __table_args__ = (UniqueConstraint("space_id", "keyword"),)

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id", ondelete="CASCADE"))
    keyword: Mapped[str] = mapped_column(String(80))
    category_id: Mapped[UUID] = mapped_column(ForeignKey("categories.id", ondelete="CASCADE"))
    priority: Mapped[int] = mapped_column(server_default=text("100"))


class MusicPresence(Base):
    __tablename__ = "music_presence"
    __table_args__ = (CheckConstraint("status IN ('playing', 'paused', 'idle')"),)

    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id"))
    share_now_playing: Mapped[bool] = mapped_column(Boolean, server_default=text("true"))
    share_history: Mapped[bool] = mapped_column(Boolean, server_default=text("true"))
    status: Mapped[str] = mapped_column(String(16), server_default="idle")
    track_title: Mapped[str | None] = mapped_column(String(300))
    artist: Mapped[str | None] = mapped_column(String(200))
    album: Mapped[str | None] = mapped_column(String(200))
    source_app: Mapped[str | None] = mapped_column(String(64))
    source_package: Mapped[str | None] = mapped_column(String(128))
    duration_ms: Mapped[int | None] = mapped_column(BigInteger)
    position_ms: Mapped[int | None] = mapped_column(BigInteger)
    artwork_url: Mapped[str | None] = mapped_column(Text)
    device_name: Mapped[str | None] = mapped_column(String(80))
    captured_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class MusicPlayHistory(Identified, Base):
    __tablename__ = "music_play_history"

    space_id: Mapped[UUID] = mapped_column(ForeignKey("spaces.id"))
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id"))
    track_title: Mapped[str] = mapped_column(String(300))
    artist: Mapped[str | None] = mapped_column(String(200))
    album: Mapped[str | None] = mapped_column(String(200))
    source_app: Mapped[str | None] = mapped_column(String(64))
    source_package: Mapped[str | None] = mapped_column(String(128))
    duration_ms: Mapped[int | None] = mapped_column(BigInteger)
    artwork_url: Mapped[str | None] = mapped_column(Text)
    device_name: Mapped[str | None] = mapped_column(String(80))
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


Index("idx_music_history_space_started", MusicPlayHistory.space_id, MusicPlayHistory.started_at.desc())
Index("idx_music_history_user_started", MusicPlayHistory.user_id, MusicPlayHistory.started_at.desc())


class MusicFilterCache(Base):
    __tablename__ = "music_filter_cache"

    cache_key: Mapped[str] = mapped_column(String(64), primary_key=True)
    source_package: Mapped[str] = mapped_column(String(128))
    track_title: Mapped[str] = mapped_column(String(300))
    artist: Mapped[str | None] = mapped_column(String(200))
    is_music: Mapped[bool] = mapped_column(Boolean)
    source: Mapped[str] = mapped_column(String(16), server_default="llm")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

"""Add member music presence, play history and filter decisions."""

import sqlalchemy as sa
from alembic import op

revision = "0002_music_presence"
down_revision = "0001_m1_schema"
branch_labels = None
depends_on = None


def upgrade():
    op.create_table(
        "music_presence",
        sa.Column("user_id", sa.Uuid, sa.ForeignKey("users.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("space_id", sa.Uuid, sa.ForeignKey("spaces.id"), nullable=False),
        sa.Column("share_now_playing", sa.Boolean, nullable=False, server_default=sa.true()),
        sa.Column("share_history", sa.Boolean, nullable=False, server_default=sa.true()),
        sa.Column("status", sa.String(16), nullable=False, server_default="idle"),
        sa.Column("track_title", sa.String(300)),
        sa.Column("artist", sa.String(200)),
        sa.Column("album", sa.String(200)),
        sa.Column("source_app", sa.String(64)),
        sa.Column("source_package", sa.String(128)),
        sa.Column("duration_ms", sa.BigInteger),
        sa.Column("position_ms", sa.BigInteger),
        sa.Column("artwork_url", sa.Text),
        sa.Column("device_name", sa.String(80)),
        sa.Column("captured_at", sa.DateTime(timezone=True)),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        sa.CheckConstraint("status IN ('playing', 'paused', 'idle')"),
    )
    op.create_table(
        "music_play_history",
        sa.Column("id", sa.Uuid, primary_key=True, server_default=sa.func.gen_random_uuid()),
        sa.Column("space_id", sa.Uuid, sa.ForeignKey("spaces.id"), nullable=False),
        sa.Column("user_id", sa.Uuid, sa.ForeignKey("users.id"), nullable=False),
        sa.Column("track_title", sa.String(300), nullable=False),
        sa.Column("artist", sa.String(200)),
        sa.Column("album", sa.String(200)),
        sa.Column("source_app", sa.String(64)),
        sa.Column("source_package", sa.String(128)),
        sa.Column("duration_ms", sa.BigInteger),
        sa.Column("artwork_url", sa.Text),
        sa.Column("device_name", sa.String(80)),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
    )
    op.create_index("idx_music_history_space_started", "music_play_history", ["space_id", sa.text("started_at DESC")])
    op.create_index("idx_music_history_user_started", "music_play_history", ["user_id", sa.text("started_at DESC")])
    op.create_table(
        "music_filter_cache",
        sa.Column("cache_key", sa.String(64), primary_key=True),
        sa.Column("source_package", sa.String(128), nullable=False),
        sa.Column("track_title", sa.String(300), nullable=False),
        sa.Column("artist", sa.String(200)),
        sa.Column("is_music", sa.Boolean, nullable=False),
        sa.Column("source", sa.String(16), nullable=False, server_default="llm"),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
    )


def downgrade():
    for table in ("music_filter_cache", "music_play_history", "music_presence"):
        op.drop_table(table)

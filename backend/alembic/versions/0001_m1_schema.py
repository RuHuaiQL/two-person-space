"""Apply the published PostgreSQL schema and seed its default space."""

import sqlparse
from alembic import op

from app.core.config import SPEC_DIR

revision = "0001_m1_schema"
down_revision = None
branch_labels = None
depends_on = None


def upgrade():
    schema = (SPEC_DIR / "db" / "schema.sql").read_text(encoding="utf-8")
    for statement in sqlparse.split(schema):
        op.execute(statement)


def downgrade():
    for table in ("category_rules", "raw_events", "transactions", "categories", "users", "spaces"):
        op.drop_table(table)

FROM ghcr.io/astral-sh/uv:0.13.3 AS uv
FROM python:3.12-slim

COPY --from=uv /uv /usr/local/bin/uv
ENV PYTHONUNBUFFERED=1 PYTHONUTF8=1 PYTHONDONTWRITEBYTECODE=1 \
    UV_LINK_MODE=copy PATH="/app/backend/.venv/bin:$PATH"
WORKDIR /app/backend

COPY backend/pyproject.toml backend/uv.lock ./
RUN uv sync --locked --no-dev --no-install-project --no-cache
COPY backend/alembic.ini ./
COPY backend/alembic ./alembic
COPY backend/app ./app
COPY duo-ledger-m1-spec/db/schema.sql /app/duo-ledger-m1-spec/db/schema.sql
COPY duo-ledger-m1-spec/docs/openapi.yaml /app/duo-ledger-m1-spec/docs/openapi.yaml

RUN groupadd --system ledger && useradd --system --gid ledger ledger
USER ledger
EXPOSE 8000
CMD ["sh", "-ec", "alembic upgrade head && python -m app.bootstrap && exec uvicorn app.main:app --host 0.0.0.0 --port 8000 --proxy-headers --forwarded-allow-ips='*'"]

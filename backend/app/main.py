from contextlib import asynccontextmanager
from functools import lru_cache

import yaml
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

from app.api.v1 import auth, health, ledger, music
from app.core.config import API_VERSION, SPEC_DIR, HttpSettings, Settings
from app.core.database import database


@lru_cache(maxsize=1)
def openapi_contract() -> dict:
    with (SPEC_DIR / "docs" / "openapi.yaml").open(encoding="utf-8") as source:
        return yaml.safe_load(source)


def create_app(settings: Settings | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(application: FastAPI):
        configured = settings or Settings()
        engine, sessions = database(configured)
        application.state.settings = configured
        application.state.sessions = sessions
        try:
            yield
        finally:
            await engine.dispose()

    app = FastAPI(title="DuoLedger API", version=API_VERSION, lifespan=lifespan,
                  docs_url="/api/docs", redoc_url=None, openapi_url="/api/openapi.json")
    app.openapi = openapi_contract
    origins = (settings or HttpSettings()).cors_origins
    if origins:
        app.add_middleware(CORSMiddleware, allow_origins=origins,
                           allow_methods=["GET", "POST", "PATCH", "DELETE", "PUT"],
                           allow_headers=["Authorization", "Content-Type"])
    for router in (health.router, auth.router, ledger.router, music.router):
        app.include_router(router, prefix="/api/v1")

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request: Request, exc: RequestValidationError) -> JSONResponse:
        errors = [{key: issue[key] for key in ("loc", "msg", "type")} for issue in exc.errors()]
        return JSONResponse(status_code=422, content={"detail": errors})

    @app.middleware("http")
    async def disable_api_caching(request: Request, call_next):
        response = await call_next(request)
        if request.url.path.startswith("/api/v1/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    return app


app = create_app()

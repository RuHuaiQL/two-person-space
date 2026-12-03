from datetime import UTC, datetime, timedelta
from functools import lru_cache
from typing import Literal
from uuid import UUID, uuid4

import jwt
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError
from fastapi import HTTPException

from app.core.config import Settings
from app.models import User
from app.schemas import TokenResponse, UserProfile

TokenKind = Literal["access", "refresh"]
TOKEN_LIFETIME = {"access": timedelta(days=7), "refresh": timedelta(days=30)}
ISSUER = "duoledger"
password_hasher = PasswordHasher()


def unauthorized() -> HTTPException:
    return HTTPException(status_code=401, detail="Invalid credentials", headers={"WWW-Authenticate": "Bearer"})


@lru_cache(maxsize=1)
def dummy_hash() -> str:
    return password_hasher.hash(str(uuid4()))


def verify_password(password: str, password_hash: str | None) -> bool:
    try:
        return password_hasher.verify(password_hash or dummy_hash(), password) and password_hash is not None
    except (VerificationError, InvalidHashError):
        return False


def sign_token(user: User, kind: TokenKind, settings: Settings) -> str:
    now = datetime.now(UTC)
    return jwt.encode(
        {"sub": str(user.id), "iss": ISSUER, "iat": now, "exp": now + TOKEN_LIFETIME[kind],
         "kind": kind, "jti": str(uuid4())},
        settings.jwt_secret.get_secret_value(),
        algorithm="HS256",
    )


def token_subject(token: str, kind: TokenKind, settings: Settings) -> UUID:
    try:
        claims = jwt.decode(
            token,
            settings.jwt_secret.get_secret_value(),
            algorithms=["HS256"],
            issuer=ISSUER,
            options={"require": ["sub", "iss", "iat", "exp", "kind", "jti"]},
        )
        if claims["kind"] != kind:
            raise unauthorized()
        return UUID(claims["sub"])
    except (jwt.InvalidTokenError, ValueError):
        raise unauthorized() from None


def token_response(user: User, settings: Settings) -> TokenResponse:
    return TokenResponse(
        access_token=sign_token(user, "access", settings),
        refresh_token=sign_token(user, "refresh", settings),
        user=UserProfile.model_validate(user),
    )

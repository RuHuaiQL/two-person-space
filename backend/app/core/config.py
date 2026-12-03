from pathlib import Path

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy.engine import URL, make_url

BACKEND_DIR = Path(__file__).resolve().parents[2]
SPEC_DIR = BACKEND_DIR.parent / "duo-ledger-m1-spec"
API_VERSION = "1.0.0"


class EnvSettings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=BACKEND_DIR / ".env", env_file_encoding="utf-8", extra="ignore"
    )


class DatabaseSettings(EnvSettings):
    database_url: SecretStr | None = None
    postgres_host: str = "127.0.0.1"
    postgres_port: int = 5432
    postgres_db: str = "duoledger"
    postgres_user: str = "duoledger"
    postgres_password: SecretStr = SecretStr("")
    def postgres_url(self) -> URL:
        if self.database_url:
            url = make_url(self.database_url.get_secret_value())
            if url.drivername != "postgresql+asyncpg":
                raise ValueError("DATABASE_URL must use postgresql+asyncpg")
            return url
        return URL.create(
            "postgresql+asyncpg",
            username=self.postgres_user,
            password=self.postgres_password.get_secret_value(),
            host=self.postgres_host,
            port=self.postgres_port,
            database=self.postgres_db,
        )


class HttpSettings(EnvSettings):
    app_domain: str = "ledger.example.com"
    cors_origins: list[str] = Field(default_factory=list)


class Settings(DatabaseSettings, HttpSettings):
    jwt_secret: SecretStr = Field(min_length=32)

    member_a_username: str = Field(default="user_a", min_length=1, max_length=40)
    member_a_display_name: str = Field(default="成员 A", min_length=1, max_length=40)
    member_a_password: SecretStr | None = None
    member_b_username: str = Field(default="user_b", min_length=1, max_length=40)
    member_b_display_name: str = Field(default="成员 B", min_length=1, max_length=40)
    member_b_password: SecretStr | None = None

    llm_api_key: SecretStr = SecretStr("")
    llm_base_url: str = "https://api.openai.com/v1"
    llm_model: str = "gpt-4o-mini"

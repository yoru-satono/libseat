from dataclasses import dataclass, field
import os
from pathlib import Path
import re

from .contract import canonical, digest

ROOT = Path(__file__).resolve().parents[1]


@dataclass(frozen=True)
class Config:
    source_id: str
    source: dict = field(repr=False)
    target: dict = field(repr=False)
    archive_root: Path

    @classmethod
    def from_env(cls):
        def endpoint(prefix):
            result = {}
            for key, pgkey in (("HOST", "host"), ("PORT", "port"), ("DB", "dbname"), ("USER", "user"), ("PASSWORD", "password")):
                value = os.environ.get(f"M1_{prefix}_{key}")
                if not value:
                    raise ValueError(f"Missing M1_{prefix}_{key}")
                result[pgkey] = int(value) if key == "PORT" else value
            result.update(connect_timeout=5, options="-c timezone=UTC", application_name="libseat_m1")
            for key, pgkey in (("HOST", "host"), ("PORT", "port")):
                value = os.environ.get(f"M1_{prefix}_CONNECT_{key}")
                if value:
                    result["_connect_"+pgkey] = int(value) if key == "PORT" else value
            return result
        source_id = os.environ.get("M1_SOURCE_ID", "")
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,64}", source_id):
            raise ValueError("M1_SOURCE_ID must be 1-64 letters, digits, underscores or hyphens")
        config = cls(source_id, endpoint("SOURCE"), endpoint("TARGET"),
                     Path(os.environ.get("M1_ARCHIVE_ROOT", ROOT / ".artifacts/m1/raw")).resolve())
        if all(config.source[k] == config.target[k] for k in ("host", "port", "dbname")):
            raise ValueError("Source and target must be different databases")
        return config

    @property
    def fingerprint(self):
        return digest(canonical({k: self.source[k] for k in ("host", "port", "dbname", "user")}))

    def redact(self, message):
        for key, value in os.environ.items():
            if key.startswith("M1_") and ("PASSWORD" in key or "SECRET" in key) and value:
                message = message.replace(value, "***")
        return message


def connection_values(endpoint):
    """Explicit transport aliases never replace the declared source identity."""
    values = endpoint.copy()
    for key in ("host", "port"):
        override = values.pop("_connect_"+key, None)
        if override is not None:
            values[key] = override
    return values


def connect(endpoint, *, admin=False):
    import psycopg
    values = connection_values(endpoint)
    if admin:
        values["user"] = os.environ["M1_TARGET_ADMIN_USER"]
        values["password"] = os.environ["M1_TARGET_ADMIN_PASSWORD"]
    return psycopg.connect(**values, autocommit=True)

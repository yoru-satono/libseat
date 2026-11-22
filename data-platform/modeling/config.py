from dataclasses import dataclass, field
import os
from pathlib import Path
import re

from ingestion.config import ROOT


@dataclass(frozen=True)
class Config:
    source_id: str
    target: dict = field(repr=False)
    artifacts: Path

    @classmethod
    def from_env(cls):
        def required(key):
            value = os.environ.get(key)
            if not value:
                raise ValueError("Missing "+key)
            return value
        source_id = required("M1_SOURCE_ID")
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", source_id):
            raise ValueError("Invalid source identity")
        target = dict(host=required("M1_TARGET_HOST"), port=int(required("M1_TARGET_PORT")),
                    dbname=required("M1_TARGET_DB"), user=required("M2_TARGET_USER"), password=required("M2_TARGET_PASSWORD"),
                    connect_timeout=5, options="-c timezone=UTC", application_name="libseat_m2")
        for key in ("HOST", "PORT"):
            value = os.environ.get("M1_TARGET_CONNECT_"+key)
            if value:
                target["_connect_"+key.lower()] = int(value) if key == "PORT" else value
        return cls(source_id, target,
                   Path(os.environ.get("M2_ARTIFACT_ROOT", ROOT/".artifacts/modeling")).resolve())

    def redact(self, message):
        for name, value in os.environ.items():
            if name.startswith(("M1_", "M2_")) and ("PASSWORD" in name or "SECRET" in name) and value:
                message = message.replace(value, "***")
        return message

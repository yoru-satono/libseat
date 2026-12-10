import os
from datetime import datetime

import httpx
import pytest


LIBRARY_ID = "a0000000-0000-0000-0000-000000000001"
MISSING_ID = "a0000000-0000-0000-0000-000000000002"


@pytest.fixture(scope="module", params=["JAVA", "DOTNET"], ids=["java", "dotnet"])
def client(request):
    env_key = f"LIBSEAT_{request.param}_BASE_URL"
    base_url = os.getenv(env_key)
    if not base_url:
        pytest.fail(f"Set {env_key} to the backend URL including /api/v1", pytrace=False)
    with httpx.Client(base_url=base_url, timeout=5) as backend_client:
        yield backend_client


def parse_offset_time(value):
    assert isinstance(value, str), f"Expected an ISO timestamp string, got {value!r}"
    parsed = datetime.fromisoformat(value)
    assert parsed.utcoffset() is not None, f"Missing timestamp offset: {value!r}"
    return parsed


def get_result(client, path, code, message, *, language=None):
    headers = {"Accept-Language": language} if language else None
    response = client.get(path, headers=headers)
    context = f"GET {response.request.url}"
    assert response.status_code == 200, f"{context}: {response.status_code} {response.text}"
    assert response.headers.get("content-type", "").startswith("application/json"), context
    result = response.json()
    assert isinstance(result, dict), f"{context}: {result!r}"
    assert set(result) == {"code", "message", "data", "timestamp"}, context
    assert result["code"] == code, context
    assert result["message"] == message, context
    parse_offset_time(result["timestamp"])
    return result["data"]


def test_seeded_library(client):
    data = get_result(client, f"/libraries/{LIBRARY_ID}", "00000", "success")
    assert isinstance(data, dict), f"Expected a library, got {data!r}"
    assert {**data, "createdAt": parse_offset_time(data.get("createdAt"))} == {
        "id": LIBRARY_ID,
        "name": "中心图书馆",
        "address": "学院路 1 号教学楼 A 区",
        "logoUrl": None,
        "createdAt": datetime.fromisoformat("2024-09-01T08:00:00+08:00"),
    }


def test_missing_library(client):
    data = get_result(client, f"/libraries/{MISSING_ID}", "A0410", "Library not found", language="en-US")
    assert data is None


def test_invalid_library_id(client):
    for invalid_id in ("not-a-uuid", LIBRARY_ID.replace("-", ""), f"%7B{LIBRARY_ID}%7D"):
        data = get_result(client, f"/libraries/{invalid_id}", "A0402", "参数格式错误")
        assert data is None, invalid_id

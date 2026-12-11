import os
import subprocess
from datetime import datetime, timedelta
from uuid import uuid4
from zoneinfo import ZoneInfo

import httpx
import pytest


def selected_backends():
    selected = os.getenv("LIBSEAT_CONTRACT_BACKEND", "both")
    if selected not in ("both", "java", "dotnet"):
        raise pytest.UsageError("LIBSEAT_CONTRACT_BACKEND must be java, dotnet, or both")
    return ["java", "dotnet"] if selected == "both" else [selected]


@pytest.fixture(scope="module", params=selected_backends())
def backend(request):
    return request.param


@pytest.fixture(scope="module")
def client(backend):
    env_key = f"LIBSEAT_{backend.upper()}_BASE_URL"
    base_url = os.getenv(env_key)
    if not base_url:
        pytest.fail(f"Set {env_key} to the backend URL including /api/v1", pytrace=False)
    with httpx.Client(base_url=base_url, timeout=5) as backend_client:
        yield backend_client


@pytest.fixture(scope="module")
def contract_db(backend):
    container = f"libseat-contract-{backend}-db"
    label = subprocess.check_output(
        ["docker", "inspect", "--format", '{{ index .Config.Labels "com.docker.compose.project" }}', container],
        text=True,
        timeout=5,
    ).strip()
    assert label == "libseat-contract", f"Expected the disposable contract database in {container}"

    def run(sql):
        return subprocess.check_output(
            ["docker", "exec", "-i", container, "psql", "-U", "libseat", "-d", "libseat", "-XqAt", "-v", "ON_ERROR_STOP=1"],
            input=sql + "\n",
            text=True,
            timeout=5,
        ).strip()

    return run


@pytest.fixture
def tomorrow():
    return datetime.now(ZoneInfo("Asia/Shanghai")).date() + timedelta(days=1)


@pytest.fixture
def catalog(contract_db):
    library, first, second, disabled = map(str, (uuid4(), uuid4(), uuid4(), uuid4()))
    contract_db(f"""
        INSERT INTO libraries (library_id, name) VALUES ('{library}', 'Contract Library');
        INSERT INTO seats (seat_id, library_id, seat_no, floor, area, has_computer, has_power, has_window, status)
        VALUES ('{first}', '{library}', 'R-001', 1, 'QUIET', true, true, false, 'AVAILABLE'),
               ('{second}', '{library}', 'R-002', 2, 'DISCUSSION', false, true, true, 'AVAILABLE'),
               ('{disabled}', '{library}', 'R-003', 1, 'QUIET', true, true, false, 'UNAVAILABLE');
    """)
    try:
        yield library, first, second, disabled
    finally:
        contract_db(f"""
            DELETE FROM notifications WHERE related_id IN (
                SELECT reservation_id FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}')
                UNION ALL SELECT waitlist_id FROM waitlists WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}')
            );
            DELETE FROM waitlists WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}');
            DELETE FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}');
            DELETE FROM system_rules WHERE library_id = '{library}';
            DELETE FROM seats WHERE library_id = '{library}';
            DELETE FROM libraries WHERE library_id = '{library}';
        """)

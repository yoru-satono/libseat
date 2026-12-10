import os
import subprocess

import httpx
import pytest


@pytest.fixture(scope="module", params=["java", "dotnet"])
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

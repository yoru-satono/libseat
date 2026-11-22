FROM apache/airflow:3.4.0-python3.12@sha256:dd2203c53aecbd5c8d4488d6c46852d4ffe656aa812b9bc6e26136c59b9d2b5f
USER root
RUN mkdir -p /opt/libseat /opt/libseat-runtime && chown -R airflow:0 /opt/libseat /opt/libseat-runtime
USER airflow
RUN pip install --no-cache-dir uv==0.13.5
ENV UV_PYTHON_INSTALL_DIR=/opt/libseat-runtime/python UV_PROJECT_ENVIRONMENT=/opt/libseat-runtime/venv
COPY --chown=airflow:0 pyproject.toml uv.lock .python-version /opt/libseat/
WORKDIR /opt/libseat
RUN uv python install 3.12.13 && uv sync --frozen
ENV LIBSEAT_PYTHON=/opt/libseat-runtime/venv/bin/python PYTHONPATH=/opt/libseat
WORKDIR /opt/airflow

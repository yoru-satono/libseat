import gzip
import hashlib
import json
import os
from pathlib import Path

from .contract import canonical


def safe_file(root, path):
    root, path = Path(root).resolve(), Path(path).resolve()
    if not path.is_relative_to(root) or path == root:
        raise ValueError("Archive path escapes configured root")
    return path


def file_digest(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def extract_file(config, run_id, table, cursor, hook):
    folder = config.archive_root / config.source_id / str(run_id)
    path = safe_file(config.archive_root, folder / f"{table.name}.jsonl.gz")
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = safe_file(config.archive_root, str(path) + ".partial")
    count, batches = 0, 0
    content_hash = hashlib.sha256()
    try:
        with open(partial, "xb") as raw:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as compressed:
                while rows := cursor.fetchmany(1000):
                    batches += 1
                    for row in rows:
                        payload = canonical(dict(zip(table.columns, row)))
                        compressed.write(payload)
                        content_hash.update(payload)
                        count += 1
                    hook("extraction_batch", table=table.name, rows=count)
                hook("before_archive_finish", table=table.name)
            raw.flush()
            os.fsync(raw.fileno())
        os.replace(partial, path)
    except BaseException:
        if partial.exists():
            partial.unlink()
        raise
    return {"table": table.name, "path": str(path), "rows": count, "batches": batches,
            "bytes": path.stat().st_size, "sha256": file_digest(path),
            "content_sha256": content_hash.hexdigest()}


def rows_from_file(config, info):
    path = safe_file(config.archive_root, info["path"])
    if file_digest(path) != info["sha256"]:
        raise ValueError("Archive checksum mismatch")
    with gzip.open(path, "rb") as stream:
        for line in stream:
            yield json.loads(line), line

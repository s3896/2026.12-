"""Send Nginx's measured edge spans to the local Zipkin v2 collector."""

import argparse
from decimal import Decimal
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener


def to_span(line):
    data = json.loads(line)
    trace_id = data["traceId"]
    span_id = data["id"]
    if not re.fullmatch(r"[a-f0-9]{32}", trace_id) or not re.fullmatch(r"[a-f0-9]{16}", span_id):
        raise ValueError("invalid nginx trace identifiers")
    end = int(Decimal(data["end"]) * 1_000_000)
    duration = max(1, int(Decimal(data["duration"]) * 1_000_000))
    return {
        "traceId": trace_id,
        "id": span_id,
        "name": f"{data['method']} {data['path']}",
        "kind": "SERVER",
        "timestamp": end - duration,
        "duration": duration,
        "localEndpoint": {"serviceName": "nginx", "ipv4": "127.0.0.1", "port": 8088},
        "tags": {
            "http.method": data["method"],
            "http.path": data["path"],
            "http.status_code": data["status"],
            "request.id": data["requestId"],
            "upstream.address": data["upstream"],
        },
    }


def follow(log, endpoint):
    # Resume from new requests at process startup. Reopen each poll to allow log rotation on Windows.
    try:
        meta = log.stat()
        identity, offset = (meta.st_dev, meta.st_ino), meta.st_size
    except FileNotFoundError:
        identity, offset = None, 0
    client = build_opener(ProxyHandler({}))
    while True:
        try:
            with log.open("rb") as file:
                meta = log.stat()
                current = (meta.st_dev, meta.st_ino)
                if current != identity or meta.st_size < offset:
                    identity, offset = current, 0
                file.seek(offset)
                batch = []
                position = offset
                for _ in range(128):
                    line = file.readline()
                    if not line.endswith(b"\n"):
                        break
                    position = file.tell()
                    try:
                        batch.append(to_span(line))
                    except (KeyError, TypeError, ValueError, ArithmeticError):
                        print("Skipped an invalid Nginx span log entry.", flush=True)
        except FileNotFoundError:
            time.sleep(1)
            continue

        if batch:
            request = Request(endpoint, data=json.dumps(batch).encode("utf-8"),
                              headers={"Content-Type": "application/json"}, method="POST")
            try:
                with client.open(request, timeout=3):
                    pass
            except HTTPError as error:
                # A temporary collector outage leaves the offset unchanged for retry.
                if error.code >= 500 or error.code == 429:
                    time.sleep(2)
                    continue
                print(f"Zipkin rejected a span batch with HTTP {error.code}.", flush=True)
            except (URLError, TimeoutError):
                time.sleep(2)
                continue
        offset = position
        if not batch:
            time.sleep(0.25)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--endpoint", default="http://127.0.0.1:9411/api/v2/spans")
    args = parser.parse_args()
    follow(args.log, args.endpoint)

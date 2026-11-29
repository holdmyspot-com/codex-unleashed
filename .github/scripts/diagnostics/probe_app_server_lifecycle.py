"""Verify ordinary command/exec streaming under the app-server's configured policy."""

import argparse
import base64
import json
import os
from pathlib import Path
import queue
import subprocess
import threading
import time


PROCESS_ID = "ci-lifecycle-probe"
MARKERS = {"stdout": b"lifecycle-stdout", "stderr": b"lifecycle-stderr"}


def receive_lines(stream, messages):
    for line in stream:
        messages.put(line)
    messages.put(None)


def send(server, message):
    server.stdin.write(json.dumps(message) + "\n")
    server.stdin.flush()


def probe(server):
    launched = time.monotonic()
    messages = queue.Queue()
    threading.Thread(target=receive_lines, args=(server.stdout, messages), daemon=True).start()

    def record(event, **fields):
        print(json.dumps({"elapsedSeconds": round(time.monotonic() - launched, 3),
                          "event": event, **fields}), flush=True)

    def read_until_response(request_id, on_notification):
        deadline = time.monotonic() + 30
        while True:
            try:
                line = messages.get(timeout=max(0, deadline - time.monotonic()))
            except queue.Empty as error:
                raise RuntimeError(f"Timeout waiting for response {request_id}") from error
            if line is None:
                raise RuntimeError(f"App-server stdout closed before response {request_id}")
            message = json.loads(line)
            if message.get("id") == request_id:
                if "error" in message:
                    raise RuntimeError(f"Request {request_id} failed: {message['error']}")
                return message["result"]
            on_notification(message)

    record("app_server_spawned", pid=server.pid)
    send(server, {"id": 1, "method": "initialize", "params": {
        "clientInfo": {"name": "ci_lifecycle_probe", "version": "1.0"},
    }})
    read_until_response(1, lambda _message: None)
    send(server, {"method": "initialized"})
    record("app_server_initialized")
    command = (["cmd.exe", "/D", "/C", "echo lifecycle-stdout & echo lifecycle-stderr 1>&2 & exit /b 7"]
               if os.name == "nt" else
               ["/bin/sh", "-c", "printf 'lifecycle-stdout\\n'; printf 'lifecycle-stderr\\n' >&2; exit 7"])
    send(server, {"id": 2, "method": "command/exec", "params": {
        "command": command, "processId": PROCESS_ID, "streamStdoutStderr": True,
    }})
    record("command_requested", processId=PROCESS_ID)
    received = {stream: bytearray() for stream in MARKERS}

    def track_output(message):
        if message.get("method") != "command/exec/outputDelta":
            return
        params = message["params"]
        if params["processId"] != PROCESS_ID:
            return
        stream = params["stream"]
        chunk = base64.b64decode(params["deltaBase64"], validate=True)
        received[stream].extend(chunk)
        record("command_output_delta", stream=stream, byteCount=len(chunk),
               capReached=params["capReached"])

    response = read_until_response(2, track_output)
    record("command_completed", processId=PROCESS_ID, exitCode=response["exitCode"])
    if response != {"exitCode": 7, "stdout": "", "stderr": ""}:
        raise RuntimeError("Unexpected command exit code or unexpected buffered output")
    for stream, marker in MARKERS.items():
        if marker not in received[stream]:
            raise RuntimeError(f"Missing fixture marker in streamed {stream}")
    record("command_output_verified", streams=list(MARKERS))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("codex", type=Path, help="Path to the candidate codex executable")
    parser.add_argument("stderr_log", type=Path, help="New file to hold app-server diagnostics")
    args = parser.parse_args()
    env = dict(os.environ, LOG_FORMAT="json", RUST_LOG="warn,codex_otel.log_only=info")
    with args.stderr_log.open("xb") as stderr_log, subprocess.Popen(
        [str(args.codex.resolve(strict=True)), "app-server"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr_log,
        text=True, encoding="utf-8", env=env,
    ) as server:
        try:
            probe(server)
        finally:
            try:
                server.stdin.close()
            except BrokenPipeError:
                pass
            forced_shutdown = False
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                forced_shutdown = True
                server.kill()
                server.wait()
            print(json.dumps({"event": "app_server_exited", "exitCode": server.returncode,
                              "forcedShutdown": forced_shutdown}), flush=True)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""AI Company v5 Termux Agent Sidecar (stdlib only).
Binds to 127.0.0.1:8643 with bearer token auth.
Endpoints:
  GET    /health
  POST   /exec                 {"command": "...", "cwd": "...", "timeout_s": 120}
  POST   /jobs                 {"command": "...", "cwd": "..."}
  GET    /jobs/<id>?since=0
  DELETE /jobs/<id>
"""
import hmac
import json
import os
import signal
import subprocess
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HOST = os.environ.get("AI_COMPANY_HOST", "127.0.0.1")
PORT = int(os.environ.get("AI_COMPANY_PORT", "8643"))
TOKEN = os.environ.get("AI_COMPANY_TOKEN", "")
LOG_PATH = os.environ.get("AI_COMPANY_LOG", os.path.expanduser("~/.ai_company_sidecar.log"))

JOBS_LOCK = threading.Lock()
JOBS = {}


def log_cmd(entry: dict) -> None:
    try:
        with open(LOG_PATH, "a", encoding="utf-8") as fh:
            fh.write(json.dumps(entry, ensure_ascii=False) + "\n")
    except Exception:
        pass


def kill_process_group(proc: subprocess.Popen) -> None:
    try:
        os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
    except Exception:
        try:
            proc.kill()
        except Exception:
            pass


def run_job_reader(job_id: str, proc: subprocess.Popen) -> None:
    while True:
        chunk = proc.stdout.read(4096) if proc.stdout else b""
        if not chunk:
            break
        text = chunk.decode("utf-8", errors="replace")
        with JOBS_LOCK:
            job = JOBS.get(job_id)
            if job is not None:
                job["output"] += text
                job["updated_at"] = time.time()
    code = proc.wait()
    with JOBS_LOCK:
        job = JOBS.get(job_id)
        if job is not None:
            job["done"] = True
            job["exit_code"] = code
            job["updated_at"] = time.time()


class SidecarHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def _send_json(self, code: int, payload: dict) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _authorized(self) -> bool:
        if not TOKEN:
            return True
        auth = self.headers.get("Authorization", "")
        expected = f"Bearer {TOKEN}"
        return hmac.compare_digest(auth, expected)

    def _read_body(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0:
            return {}
        data = self.rfile.read(length)
        return json.loads(data.decode("utf-8"))

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self._send_json(200, {
                "ok": True,
                "service": "termux_agent_server",
                "version": "5.0",
                "python": sys.version.split()[0],
                "cwd": os.getcwd(),
                "auth_enabled": bool(TOKEN),
            })
            return

        if not self._authorized():
            self._send_json(401, {"error": "Unauthorized"})
            return

        if parsed.path.startswith("/jobs/"):
            job_id = parsed.path.split("/jobs/", 1)[1].strip("/")
            qs = parse_qs(parsed.query)
            since = max(0, int(qs.get("since", ["0"])[0]))
            with JOBS_LOCK:
                job = JOBS.get(job_id)
                if job is None:
                    self._send_json(404, {"error": f"Job not found: {job_id}"})
                    return
                out = job["output"]
                self._send_json(200, {
                    "job_id": job_id,
                    "chunk": out[since:],
                    "next_offset": len(out),
                    "done": job["done"],
                    "exit_code": job["exit_code"],
                })
            return

        self._send_json(404, {"error": "Not found"})

    def do_POST(self):
        if not self._authorized():
            self._send_json(401, {"error": "Unauthorized"})
            return

        parsed = urlparse(self.path)
        try:
            body = self._read_body()
        except Exception as ex:
            self._send_json(400, {"error": f"Invalid JSON: {ex}"})
            return

        command = str(body.get("command", "")).strip()
        if not command:
            self._send_json(400, {"error": "command is required"})
            return
        cwd = body.get("cwd") or None
        if cwd and not os.path.isdir(cwd):
            cwd = None

        if parsed.path == "/exec":
            timeout_s = max(1, min(600, int(body.get("timeout_s", 120))))
            t0 = time.time()
            proc = subprocess.Popen(
                command,
                shell=True,
                cwd=cwd,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                start_new_session=True,
            )
            timed_out = False
            try:
                stdout_b, stderr_b = proc.communicate(timeout=timeout_s)
                exit_code = proc.returncode
            except subprocess.TimeoutExpired:
                timed_out = True
                kill_process_group(proc)
                stdout_b, stderr_b = proc.communicate()
                exit_code = -1
            duration_ms = int((time.time() - t0) * 1000)
            log_cmd({"ts": time.time(), "op": "exec", "cmd": command[:300], "exit": exit_code, "timeout": timed_out, "ms": duration_ms})
            self._send_json(200, {
                "exit_code": exit_code,
                "stdout": stdout_b.decode("utf-8", errors="replace"),
                "stderr": stderr_b.decode("utf-8", errors="replace"),
                "duration_ms": duration_ms,
                "timed_out": timed_out,
                "backend": "termux_http_sidecar",
            })
            return

        if parsed.path == "/jobs":
            job_id = uuid.uuid4().hex[:12]
            proc = subprocess.Popen(
                command,
                shell=True,
                cwd=cwd,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                start_new_session=True,
            )
            with JOBS_LOCK:
                JOBS[job_id] = {
                    "proc": proc,
                    "output": "",
                    "done": False,
                    "exit_code": None,
                    "created_at": time.time(),
                    "updated_at": time.time(),
                    "command": command[:300],
                }
            t = threading.Thread(target=run_job_reader, args=(job_id, proc), daemon=True)
            t.start()
            log_cmd({"ts": time.time(), "op": "job_start", "job_id": job_id, "cmd": command[:300]})
            self._send_json(200, {"job_id": job_id, "backend": "termux_http_sidecar"})
            return

        self._send_json(404, {"error": "Not found"})

    def do_DELETE(self):
        if not self._authorized():
            self._send_json(401, {"error": "Unauthorized"})
            return
        parsed = urlparse(self.path)
        if parsed.path.startswith("/jobs/"):
            job_id = parsed.path.split("/jobs/", 1)[1].strip("/")
            with JOBS_LOCK:
                job = JOBS.get(job_id)
                if job is None:
                    self._send_json(404, {"error": f"Job not found: {job_id}"})
                    return
                proc = job["proc"]
            kill_process_group(proc)
            with JOBS_LOCK:
                job["done"] = True
                if job["exit_code"] is None:
                    job["exit_code"] = -9
            log_cmd({"ts": time.time(), "op": "job_kill", "job_id": job_id})
            self._send_json(200, {"job_id": job_id, "killed": True})
            return
        self._send_json(404, {"error": "Not found"})


if __name__ == "__main__":
    server = ThreadingHTTPServer((HOST, PORT), SidecarHandler)
    print(f"AI Company Termux sidecar listening on http://{HOST}:{PORT} (auth={'on' if TOKEN else 'off'})")
    server.serve_forever()

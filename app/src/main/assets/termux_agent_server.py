#!/usr/bin/env python3
"""AI Company v6 Termux & Remote Agent Sidecar (stdlib only).
Binds to 127.0.0.1:8643 (or AI_COMPANY_HOST/PORT) with bearer token auth.
Endpoints:
  GET    /health
  GET    /logs?lines=100
  POST   /exec                 {"command": "...", "cwd": "...", "timeout_s": 120}
  POST   /jobs                 {"command": "...", "cwd": "..."}
  GET    /jobs/<id>?since=0
  DELETE /jobs/<id>
  GET    /fs/ls?path=.&recursive=false
  GET    /fs/get?path=...
  PUT    /fs/put               {"path": "...", "content_b64": "...", "mkdirs": true}
  GET    /mcp
  POST   /mcp/spawn            {"name": "...", "command": "python3", "args": [...], "env": {...}}
  POST   /mcp/<id>/rpc         {"jsonrpc": "2.0", "id": 1, "method": "...", "params": {...}}
  DELETE /mcp/<id>
"""
import base64
import hashlib
import hmac
import json
import os
import platform
import shutil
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
WORKSPACE_ROOT = os.path.realpath(os.environ.get("AI_COMPANY_WORKSPACE", os.getcwd()))
MAX_FS_BYTES = int(os.environ.get("AI_COMPANY_MAX_FS_BYTES", str(10 * 1024 * 1024)))

JOBS_LOCK = threading.Lock()
JOBS = {}
MCP_LOCK = threading.Lock()
MCP_PROCS = {}


def shutdown_mcp_procs() -> None:
    with MCP_LOCK:
        items = list(MCP_PROCS.values())
        MCP_PROCS.clear()
    for entry in items:
        kill_process_group(entry["proc"])


def build_safe_env(extra_env: dict) -> dict:
    env = dict(os.environ)
    if isinstance(extra_env, dict):
        for k, v in extra_env.items():
            ks = str(k).strip()
            if ks and all(c.isalnum() or c == "_" for c in ks):
                env[ks] = str(v)
    return env


def log_cmd(entry: dict) -> None:
    try:
        parent = os.path.dirname(LOG_PATH)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(LOG_PATH, "a", encoding="utf-8") as fh:
            fh.write(json.dumps(entry, ensure_ascii=False) + "\n")
    except Exception:
        pass


def read_log_tail(lines: int) -> list:
    safe_n = max(1, min(500, lines))
    if not os.path.isfile(LOG_PATH):
        return []
    try:
        with open(LOG_PATH, "r", encoding="utf-8", errors="replace") as fh:
            all_lines = fh.read().splitlines()
        return all_lines[-safe_n:]
    except Exception:
        return []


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


def jail_path(rel_path: str) -> tuple:
    raw = (rel_path or ".").replace("\\", "/").strip()
    if raw.startswith("/") or ".." in raw.split("/"):
        raise PermissionError(f"Path traversal blocked: {rel_path}")
    cleaned = raw.lstrip("/") or "."
    root_real = os.path.realpath(WORKSPACE_ROOT)
    candidate_raw = os.path.normpath(os.path.join(root_real, cleaned))
    candidate_real = os.path.realpath(candidate_raw)
    if candidate_real != root_real and not candidate_real.startswith(root_real + os.sep):
        raise PermissionError(f"Symlink/path escape blocked: {rel_path}")
    rel_clean = os.path.relpath(candidate_real, root_real).replace("\\", "/")
    return candidate_real, ("." if rel_clean == "." else rel_clean)


def disk_free_mb(path: str) -> int:
    try:
        usage = shutil.disk_usage(path)
        return int(usage.free // (1024 * 1024))
    except Exception:
        return -1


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
        if length > MAX_FS_BYTES * 2:
            raise ValueError("Payload too large")
        data = self.rfile.read(length)
        return json.loads(data.decode("utf-8"))

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self._send_json(200, {
                "ok": True,
                "service": "termux_agent_server",
                "version": "6.0",
                "os": platform.system().lower(),
                "python": sys.version.split()[0],
                "node": bool(shutil.which("node")),
                "git": bool(shutil.which("git")),
                "pip": bool(shutil.which("pip3") or shutil.which("pip")),
                "cwd": os.getcwd(),
                "workspace_root": WORKSPACE_ROOT,
                "disk_free_mb": disk_free_mb(WORKSPACE_ROOT),
                "auth_enabled": bool(TOKEN),
            })
            return

        if not self._authorized():
            self._send_json(401, {"error": "Unauthorized"})
            return

        if parsed.path == "/logs":
            qs = parse_qs(parsed.query)
            n = int(qs.get("lines", ["100"])[0])
            self._send_json(200, {"log_path": LOG_PATH, "lines": read_log_tail(n)})
            return

        if parsed.path == "/fs/ls":
            qs = parse_qs(parsed.query)
            rel = qs.get("path", ["."])[0]
            recursive = qs.get("recursive", ["false"])[0].lower() == "true"
            try:
                target, clean_rel = jail_path(rel)
            except PermissionError as ex:
                self._send_json(403, {"error": str(ex)})
                return
            if not os.path.isdir(target):
                self._send_json(404, {"error": f"Directory not found: {clean_rel}"})
                return
            entries = []
            root_real = os.path.realpath(WORKSPACE_ROOT)
            if recursive:
                for dirpath, dirnames, filenames in os.walk(target, followlinks=False):
                    dirnames[:] = [d for d in sorted(dirnames) if not d.startswith(".git") and not os.path.islink(os.path.join(dirpath, d))]
                    for name in sorted(filenames):
                        full = os.path.join(dirpath, name)
                        if os.path.islink(full):
                            continue
                        st = os.stat(full)
                        entries.append({
                            "name": name,
                            "path": os.path.relpath(full, root_real).replace("\\", "/"),
                            "is_dir": False,
                            "size": st.st_size,
                            "mtime": int(st.st_mtime * 1000),
                        })
                        if len(entries) >= 500:
                            break
                    if len(entries) >= 500:
                        break
            else:
                for name in sorted(os.listdir(target)):
                    full = os.path.join(target, name)
                    if os.path.islink(full):
                        continue
                    st = os.stat(full)
                    entries.append({
                        "name": name,
                        "path": os.path.relpath(full, root_real).replace("\\", "/"),
                        "is_dir": os.path.isdir(full),
                        "size": st.st_size if not os.path.isdir(full) else 0,
                        "mtime": int(st.st_mtime * 1000),
                    })
                    if len(entries) >= 500:
                        break
            self._send_json(200, {"path": clean_rel, "entries": entries})
            return

        if parsed.path == "/fs/get":
            qs = parse_qs(parsed.query)
            rel = qs.get("path", [""])[0]
            if not rel:
                self._send_json(400, {"error": "path query param is required"})
                return
            try:
                target, clean_rel = jail_path(rel)
            except PermissionError as ex:
                self._send_json(403, {"error": str(ex)})
                return
            if os.path.islink(target) or not os.path.isfile(target):
                self._send_json(404, {"error": f"File not found: {clean_rel}"})
                return
            size = os.path.getsize(target)
            if size > MAX_FS_BYTES:
                self._send_json(413, {"error": f"File exceeds max cap ({MAX_FS_BYTES} bytes)"})
                return
            with open(target, "rb") as fh:
                raw = fh.read()
            self._send_json(200, {
                "path": clean_rel,
                "size": len(raw),
                "sha256": hashlib.sha256(raw).hexdigest(),
                "content_b64": base64.b64encode(raw).decode("ascii"),
            })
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

        if parsed.path == "/mcp":
            with MCP_LOCK:
                servers = [
                    {
                        "id": sid,
                        "name": meta["name"],
                        "command": meta["command"],
                        "alive": meta["proc"].poll() is None,
                        "created_at": meta["created_at"],
                    }
                    for sid, meta in MCP_PROCS.items()
                ]
            self._send_json(200, {"servers": servers})
            return

        self._send_json(404, {"error": "Not found"})

    def do_PUT(self):
        if not self._authorized():
            self._send_json(401, {"error": "Unauthorized"})
            return
        parsed = urlparse(self.path)
        if parsed.path != "/fs/put":
            self._send_json(404, {"error": "Not found"})
            return
        try:
            body = self._read_body()
        except Exception as ex:
            self._send_json(400, {"error": f"Invalid body: {ex}"})
            return
        rel = str(body.get("path", "")).strip()
        b64 = body.get("content_b64", "")
        if not rel:
            self._send_json(400, {"error": "path is required"})
            return
        try:
            raw = base64.b64decode(b64.encode("ascii"), validate=True)
        except Exception as ex:
            self._send_json(400, {"error": f"Invalid base64: {ex}"})
            return
        if len(raw) > MAX_FS_BYTES:
            self._send_json(413, {"error": f"File exceeds max cap ({MAX_FS_BYTES} bytes)"})
            return
        try:
            target, clean_rel = jail_path(rel)
        except PermissionError as ex:
            self._send_json(403, {"error": str(ex)})
            return
        if os.path.islink(target):
            self._send_json(403, {"error": "Refusing to write through symlink"})
            return
        if body.get("mkdirs", True):
            os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as fh:
            fh.write(raw)
        log_cmd({"ts": time.time(), "op": "fs_put", "path": clean_rel, "bytes": len(raw)})
        self._send_json(200, {
            "ok": True,
            "path": clean_rel,
            "size": len(raw),
            "sha256": hashlib.sha256(raw).hexdigest(),
        })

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

        if parsed.path == "/mcp/spawn":
            cmd_name = str(body.get("command", "")).strip()
            raw_args = body.get("args", [])
            raw_env = body.get("env", {})
            server_name = str(body.get("name", cmd_name)).strip() or cmd_name
            if not cmd_name or "\x00" in cmd_name:
                self._send_json(400, {"error": "Valid non-empty command string is required"})
                return
            if not isinstance(raw_args, list):
                self._send_json(400, {"error": "args must be a JSON array of strings"})
                return
            argv = [cmd_name] + [str(a) for a in raw_args if "\x00" not in str(a)]
            cwd = body.get("cwd") or WORKSPACE_ROOT
            if not os.path.isdir(cwd):
                cwd = WORKSPACE_ROOT
            try:
                proc = subprocess.Popen(
                    argv,
                    shell=False,
                    cwd=cwd,
                    env=build_safe_env(raw_env),
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    bufsize=0,
                    start_new_session=True,
                )
            except Exception as ex:
                self._send_json(500, {"error": f"Failed to spawn MCP server: {ex}"})
                return
            mcp_id = uuid.uuid4().hex[:12]
            with MCP_LOCK:
                MCP_PROCS[mcp_id] = {
                    "id": mcp_id,
                    "name": server_name,
                    "command": argv,
                    "proc": proc,
                    "rpc_lock": threading.Lock(),
                    "created_at": time.time(),
                }
            log_cmd({"ts": time.time(), "op": "mcp_spawn", "id": mcp_id, "name": server_name})
            self._send_json(200, {"id": mcp_id, "name": server_name, "alive": proc.poll() is None})
            return

        if parsed.path.startswith("/mcp/") and parsed.path.endswith("/rpc"):
            mcp_id = parsed.path[len("/mcp/"):-len("/rpc")].strip("/")
            with MCP_LOCK:
                entry = MCP_PROCS.get(mcp_id)
            if entry is None:
                self._send_json(404, {"error": f"MCP server not found: {mcp_id}"})
                return
            proc = entry["proc"]
            if proc.poll() is not None:
                self._send_json(410, {"error": f"MCP server exited with code {proc.returncode}"})
                return
            line_bytes = (json.dumps(body, ensure_ascii=False) + "\n").encode("utf-8")
            with entry["rpc_lock"]:
                try:
                    proc.stdin.write(line_bytes)
                    proc.stdin.flush()
                    resp_line = proc.stdout.readline()
                except Exception as ex:
                    self._send_json(502, {"error": f"MCP stdio I/O failed: {ex}"})
                    return
            if not resp_line:
                err_txt = ""
                try:
                    if proc.stderr and proc.poll() is not None:
                        err_txt = proc.stderr.read(512).decode("utf-8", errors="replace")
                except Exception:
                    pass
                self._send_json(502, {"error": f"MCP server closed stdout. {err_txt}".strip()})
                return
            try:
                parsed_resp = json.loads(resp_line.decode("utf-8", errors="replace").strip())
            except Exception as ex:
                self._send_json(502, {"error": f"Invalid JSON from MCP stdio server: {ex}"})
                return
            self._send_json(200, parsed_resp)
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
        if parsed.path.startswith("/mcp/"):
            mcp_id = parsed.path.split("/mcp/", 1)[1].strip("/")
            with MCP_LOCK:
                entry = MCP_PROCS.pop(mcp_id, None)
            if entry is None:
                self._send_json(404, {"error": f"MCP server not found: {mcp_id}"})
                return
            kill_process_group(entry["proc"])
            log_cmd({"ts": time.time(), "op": "mcp_kill", "id": mcp_id})
            self._send_json(200, {"id": mcp_id, "killed": True})
            return
        self._send_json(404, {"error": "Not found"})


if __name__ == "__main__":
    os.makedirs(WORKSPACE_ROOT, exist_ok=True)
    server = ThreadingHTTPServer((HOST, PORT), SidecarHandler)
    print(f"AI Company v6 sidecar listening on http://{HOST}:{PORT} (workspace={WORKSPACE_ROOT}, auth={'on' if TOKEN else 'off'})")
    try:
        server.serve_forever()
    finally:
        shutdown_mcp_procs()

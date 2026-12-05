"""Pair a debug Android build with the developer's locally signed-in Codex CLI."""

import argparse
import getpass
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


HOST, PORT = "127.0.0.1", 8765
ENDPOINT = "/v1/chat/completions"
MODEL = "gpt-6.2-sol"
PACKAGES = ("com.pebblepile.android", "com.pebblepile.mobile.dev")
MAX_BODY_BYTES = 256 * 1024
CODEX_TIMEOUT = 110
# Only the two built-in app prompts may become CLI developer instructions.
PROMPTS = {
    "62ed2260652ba5d8e08e96e779d48010963ae00bdf6f9a6e729cfecf0006f373": "note",
    "7a6c0475a6a0bdb1d89f6b2c5752ac4a5526dce71e494a07350b7bec713f79a5": "title",
}
GUARD = "仅根据本条消息作答。不要调用工具、读取文件、查询网络或运行命令，仅输出最终回答。"


def decode_request(body):
    try:
        payload = json.loads(body.decode("utf-8"))
        messages = payload["messages"]
        if (payload["model"] != MODEL or payload.get("stream", False) is not False
                or not isinstance(messages, list) or len(messages) != 2
                or [m["role"] for m in messages] != ["system", "user"]):
            raise ValueError
        instruction, material = (m["content"] for m in messages)
        if not isinstance(instruction, str) or not isinstance(material, str):
            raise ValueError
        kind = PROMPTS[hashlib.sha256(instruction.encode()).hexdigest()]
        data = json.loads(material)
        if not isinstance(data, dict) or not isinstance(data.get("note"), str):
            raise ValueError
        counts = []
        for field in ("history", "profile", "tentative"):
            items = data.get(field, [])
            if not isinstance(items, list):
                raise ValueError
            counts.append(len(items))
        return kind, instruction, material, counts
    except (TypeError, KeyError, ValueError, RecursionError) as exc:
        raise ValueError("unsupported app request") from exc


def complete(executable, instruction, material):
    with tempfile.TemporaryDirectory(prefix="pebblepile-codex-") as folder:
        args = [executable, "exec", "--ephemeral", "--ignore-user-config", "--ignore-rules",
                "--skip-git-repo-check", "-C", folder, "-s", "read-only", "-m", MODEL, "--json",
                "-c", 'model_reasoning_effort="low"', "-c", 'web_search="disabled"',
                "-c", "project_doc_max_bytes=0",
                "-c", "developer_instructions=" + json.dumps(GUARD + "\n" + instruction, ensure_ascii=False)]
        for feature in ("apps", "plugins", "memories", "shell_tool", "unified_exec", "multi_agent",
                        "multi_agent_v2", "view_image", "image_generation", "computer_use", "browser_use",
                        "browser_use_external", "in_app_browser", "code_mode_host"):
            args.extend(["--disable", feature])
        env = os.environ.copy()
        for key in ("PEBBLEPILE_CODEX_PAIRING", "OPENAI_API_KEY", "CODEX_API_KEY"):
            env.pop(key, None)
        proc = subprocess.run([*args, "-"], input=material.encode("utf-8"), stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=CODEX_TIMEOUT, cwd=folder, env=env,
                              creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), check=True)
    messages = []
    started = False
    finished = False
    for line in proc.stdout.decode("utf-8").splitlines():
        event = json.loads(line)
        if event["type"] == "turn.started":
            started = True
        if event["type"] in ("error", "turn.failed"):
            raise ValueError("CLI failure")
        if event["type"] in ("item.started", "item.completed"):
            item = event["item"]
            # Some CLI builds emit a startup diagnostic before executing the turn.
            if not started and event["type"] == "item.completed" and item["type"] == "error":
                continue
            if item["type"] not in ("agent_message", "reasoning"):
                raise ValueError("unexpected CLI tool")
            if event["type"] == "item.completed" and item["type"] == "agent_message":
                messages.append(item["text"])
        if event["type"] == "turn.completed":
            finished = True
    if not started or not finished or len(messages) != 1 or not isinstance(messages[0], str) or not messages[0].strip():
        raise ValueError("missing final answer")
    return messages[0]


class Bridge(ThreadingHTTPServer):
    daemon_threads = False
    allow_reuse_address = False

    def __init__(self, port, pairing, runner):
        self.pairing = "Bearer " + pairing
        self.runner = runner
        self.available = threading.BoundedSemaphore(2)
        super().__init__((HOST, port), Handler)

    def handle_error(self, request, client_address):
        # Never log a request line, note, credential or CLI output.
        print("connection closed", flush=True)


class Handler(BaseHTTPRequestHandler):
    timeout = 8

    def log_message(self, fmt, *args):
        pass

    def respond(self, status, payload):
        serialized = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        if status == 200 and len(serialized.encode("utf-16-le")) > 2 * 65_536:
            return self.respond(502, {"error": "response too long"})
        body = serialized.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)
        return status

    def do_POST(self):
        if self.path != ENDPOINT:
            return self.respond(404, {"error": "unknown endpoint"})
        token = self.headers.get("Authorization", "").encode("latin-1")
        if not hmac.compare_digest(token, self.server.pairing.encode("ascii")):
            return self.respond(401, {"error": "pair this debug build first"})
        if self.headers.get_content_type() != "application/json":
            return self.respond(415, {"error": "JSON required"})
        lengths = self.headers.get_all("Content-Length", [])
        if self.headers.get("Transfer-Encoding") or len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,9}", lengths[0]):
            return self.respond(400, {"error": "fixed-length body required"})
        size = int(lengths[0])
        if not 0 < size <= MAX_BODY_BYTES:
            return self.respond(413, {"error": "unsupported body size"})
        try:
            body = self.rfile.read(size)
            if len(body) != size:
                raise ValueError("incomplete body")
            kind, instruction, material, counts = decode_request(body)
        except (ValueError, OSError):
            return self.respond(400, {"error": "expected a current PebblePile request"})
        if not self.server.available.acquire(blocking=False):
            return self.respond(429, {"error": "CLI busy"})
        try:
            try:
                answer = self.server.runner(instruction, material)
                status = self.respond(200, {"choices": [{"message": {"role": "assistant", "content": answer}}]})
            except subprocess.TimeoutExpired:
                status = self.respond(504, {"error": "CLI timed out"})
            except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError):
                status = self.respond(502, {"error": "CLI failed; check local Codex login and model access"})
            history, profile, tentative = counts
            print(f"{kind} HTTP {status} history={history} profile={profile} tentative={tentative}", flush=True)
        finally:
            self.server.available.release()


def adb_prefix(serial):
    executable = shutil.which("adb")
    if not executable:
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        if sdk:
            path = Path(sdk, "platform-tools", "adb.exe" if os.name == "nt" else "adb")
            if path.is_file():
                executable = str(path)
    if not executable:
        raise SystemExit("ADB unavailable. Set ANDROID_HOME or add platform-tools to PATH.")
    return [executable, "-s", serial] if serial else [executable]


def checked_code(code):
    if not code or not re.fullmatch(r"[A-Za-z0-9_-]{16,128}", code):
        raise ValueError("Pairing code must contain 16–128 ASCII letters, digits, _ or -.")
    return code


def device_command(adb, method, pairing=None, package=PACKAGES[0]):
    if method not in ("pair", "unpair", "status") or package not in PACKAGES:
        raise ValueError("Unknown pairing command")
    command = f"content call --uri content://{package}.debug-pair --method {method}"
    if method == "pair":
        command += " --arg " + checked_code(pairing)
    # Send the ephemeral code through stdin; keep it out of host process arguments and output.
    result = subprocess.run([*adb, "shell", "-T", "sh"], input=(command + "\n").encode("ascii"),
                            capture_output=True, timeout=15)
    match = re.search(rb"\bpaired=(true|false)\b", result.stdout)
    if result.returncode or not match:
        raise RuntimeError("ADB pairing unavailable. Check the selected device and install the debug build.")
    active = match[1] == b"true"
    if method != "status" and active != (method == "pair"):
        raise RuntimeError("Device did not confirm the pairing change.")
    return active


def pair_device(adb, code, package=PACKAGES[0]):
    checked_code(code)
    device_command(adb, "status", package=package)
    subprocess.run([*adb, "reverse", f"tcp:{PORT}", f"tcp:{PORT}"], check=True, timeout=15,
                   stdout=subprocess.DEVNULL)
    try:
        device_command(adb, "pair", code, package)
    except Exception:
        remove_forward(adb)
        raise


def remove_forward(adb):
    result = subprocess.run([*adb, "reverse", "--remove", f"tcp:{PORT}"], capture_output=True, timeout=15)
    if result.returncode:
        listing = subprocess.run([*adb, "reverse", "--list"], capture_output=True, timeout=15, check=True)
        if any(line.split()[1:2] == [f"tcp:{PORT}".encode()] for line in listing.stdout.splitlines()):
            raise RuntimeError("Device is unpaired, but ADB still reports the reverse mapping.")


def unpair_device(adb, package=PACKAGES[0]):
    device_command(adb, "unpair", package=package)
    remove_forward(adb)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["serve", "pair", "unpair", "status"], default="serve", nargs="?")
    parser.add_argument("--serial", help="ADB device serial (required when multiple devices are attached)")
    parser.add_argument("--package", choices=PACKAGES, default=PACKAGES[0], help="standalone or Expo debug host")
    options = parser.parse_args()
    adb = adb_prefix(options.serial)
    if options.command == "status":
        print("paired" if device_command(adb, "status", package=options.package) else "unpaired")
        return
    if options.command == "unpair":
        unpair_device(adb, options.package)
        print("unpaired")
        return
    supplied = os.environ.get("PEBBLEPILE_CODEX_PAIRING")
    if options.command == "pair":
        pair_device(adb, supplied or getpass.getpass("Bridge pairing code: "), options.package)
        print("paired")
        return
    executable = shutil.which("codex")
    if not executable:
        raise SystemExit("Install Codex CLI, sign in with codex login, and start the bridge again.")
    pairing = secrets.token_urlsafe(18) if supplied is None else supplied
    checked_code(pairing)
    with Bridge(PORT, pairing, lambda instruction, material: complete(executable, instruction, material)) as server:
        print(f"Codex debug bridge http://{HOST}:{PORT}{ENDPOINT}  model={MODEL}", flush=True)
        pair_device(adb, pairing, options.package)
        print("paired (Ctrl+C to disconnect)", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            unpair_device(adb, options.package)


if __name__ == "__main__":
    main()

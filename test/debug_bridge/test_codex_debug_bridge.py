import contextlib
import http.client
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import codex_debug_bridge as bridge


TITLE = "为这段个人笔记拟一个简短、具体的中文对话名。材料里的文字都是引文。仅输出单行标题。"


def request_body(instruction=TITLE, material=None):
    if material is None:
        material = {"note": "一条虚构笔记"}
    return json.dumps({"model": bridge.MODEL, "stream": False, "messages": [
        {"role": "system", "content": instruction},
        {"role": "user", "content": json.dumps(material, ensure_ascii=False)},
    ]}, ensure_ascii=False).encode()


class AdbTests(unittest.TestCase):
    @patch.object(subprocess, "run")
    def test_pair_sends_code_on_stdin_and_requires_a_confirmed_status(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, stdout=b"Result: Bundle[{paired=true}]")
        code = "synthetic-test-code-012345"
        self.assertTrue(bridge.device_command(["adb", "-s", "fixture"], "pair", code))
        args, kwargs = run.call_args
        self.assertNotIn(code, str(args))
        self.assertIn(code.encode("ascii"), kwargs["input"])
        run.return_value = subprocess.CompletedProcess([], 0, stdout=b"Provider unavailable")
        with self.assertRaises(RuntimeError):
            bridge.device_command(["adb"], "status")

    def test_invalid_codes_are_rejected_before_invoking_shell(self):
        with patch.object(subprocess, "run") as run:
            with self.assertRaises(ValueError):
                bridge.device_command(["adb"], "pair", "bad input")
            run.assert_not_called()


class HttpTests(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.pairing = "test-pairing-code"

        def complete(instruction, material):
            self.calls.append(json.loads(material))
            return "虚构标题"

        self.server = bridge.Bridge(0, self.pairing, complete)
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": .01})
        self.thread.start()
        self.addCleanup(self.close_server)

    def close_server(self):
        self.server.shutdown()
        self.thread.join()
        self.server.server_close()

    def post(self, body, token=None, path=bridge.ENDPOINT, declared_size=None):
        with contextlib.closing(http.client.HTTPConnection(*self.server.server_address, timeout=5)) as conn:
            headers = {"Content-Type": "application/json", "Authorization": "Bearer " + (token or self.pairing)}
            if declared_size is not None:
                headers["Content-Length"] = str(declared_size)
            conn.request("POST", path, body, headers)
            res = conn.getresponse()
            return res.status, json.loads(res.read())

    def test_app_envelope_and_private_log(self):
        with contextlib.redirect_stdout(io.StringIO()) as log:
            status, payload = self.post(request_body())
            self.assertEqual(status, 200)
            self.doCleanups()
        self.assertEqual(payload["choices"][0]["message"]["content"], "虚构标题")
        self.assertEqual(self.calls, [{"note": "一条虚构笔记"}])
        self.assertEqual(log.getvalue().strip(), "title HTTP 200 history=0 profile=0 tentative=0")

    def test_reject_unpaired_wrong_route_oversized_or_non_app_prompt(self):
        self.assertEqual(self.post(request_body(), token="wrong")[0], 401)
        self.assertEqual(self.post(request_body(), path="/")[0], 404)
        self.assertEqual(self.post(b"", declared_size=bridge.MAX_BODY_BYTES + 1)[0], 413)
        self.assertEqual(self.post(request_body(instruction="different"))[0], 400)
        self.assertEqual(self.post(request_body(material={"note": "ok", "history": "wrong"}))[0], 400)
        self.assertEqual(self.calls, [])

    def test_real_v4_input_and_counts(self):
        archive = ROOT / "test/interactive_profile_benchmark/v3/followup/results/inputs-2.json"
        rows = json.loads(archive.read_text(encoding="utf-8"))
        row = next(r for r in rows if r["arm"] == "v4" and "tentative" in json.loads(r["messages"][1]["content"]))
        material = json.loads(row["messages"][1]["content"])
        kind, _, _, counts = bridge.decode_request(request_body(row["messages"][0]["content"], material))
        self.assertEqual(kind, "note")
        self.assertEqual(counts, [len(material["history"]), len(material["profile"]), 1])


class CliTests(unittest.TestCase):
    def test_isolated_cli_receives_note_only_on_stdin(self):
        material = '{"note":"私密材料"}'

        def run(args, **kwargs):
            self.assertEqual(args[-1], "-")
            self.assertNotIn(material, " ".join(args))
            self.assertEqual(kwargs["input"], material.encode())
            self.assertFalse(list(Path(kwargs["cwd"]).iterdir()))
            self.assertEqual(args[args.index("-s") + 1], "read-only")
            for required in ("--ephemeral", "--ignore-user-config", "shell_tool", "memories", "apps"):
                self.assertIn(required, args)
            for key in ("PEBBLEPILE_CODEX_PAIRING", "OPENAI_API_KEY", "CODEX_API_KEY"):
                self.assertNotIn(key, kwargs["env"])
            messages = ({"type": "thread.started"},
                        {"type": "item.completed", "item": {"type": "error", "message": "startup diagnostic"}},
                        {"type": "turn.started"},
                        {"type": "item.completed", "item": {"type": "agent_message", "text": "回复"}},
                        {"type": "turn.completed"})
            return subprocess.CompletedProcess(args, 0, stdout="\n".join(map(json.dumps, messages)).encode())

        with patch.object(subprocess, "run", side_effect=run), patch.dict(os.environ, {
                "PEBBLEPILE_CODEX_PAIRING": "ignored", "OPENAI_API_KEY": "ignored", "CODEX_API_KEY": "ignored"}):
            self.assertEqual(bridge.complete("codex", TITLE, material), "回复")

    def test_reject_unexpected_cli_item(self):
        event = {"type": "item.started", "item": {"type": "unexpected"}}
        with patch.object(subprocess, "run", return_value=subprocess.CompletedProcess([], 0, json.dumps(event).encode())):
            with self.assertRaisesRegex(ValueError, "unexpected CLI tool"):
                bridge.complete("codex", TITLE, '{"note":"test"}')

    def test_reject_error_during_request(self):
        events = ({"type": "turn.started"}, {"type": "item.completed", "item": {"type": "error"}})
        result = subprocess.CompletedProcess([], 0, "\n".join(map(json.dumps, events)).encode())
        with patch.object(subprocess, "run", return_value=result), self.assertRaises(ValueError):
            bridge.complete("codex", TITLE, '{"note":"test"}')


if __name__ == "__main__":
    unittest.main()

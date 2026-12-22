"""A stand-in for llama-server. *answer* decides what it says: a dict (the form),
a string (sent as is), or a function of the SMS text. All messages are invented."""
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

EMPTY = {"kind": "unknown", "amount": None, "currency": None, "digits": None, "merchant": None, "person": None,
         "balance": None, "limit": None, "date": None, "time": None, "ref": None, "category": "other"}


def form(kind, **fields):
    assert set(fields) <= set(EMPTY)
    return {**EMPTY, "kind": kind, **fields}


class FakeLlama:
    def __init__(self):
        self.answer, self.delay, self.status, self.seen = EMPTY, 0, 200, []
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def _send(self, code, body):
                try:
                    self.send_response(code)
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError):
                    pass

            def do_GET(self):
                self._send(fake.status, b'{"status":"ok"}')

            def do_POST(self):
                request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                fake.seen.append(request)
                time.sleep(fake.delay)
                sms = request["messages"][-1]["content"].split("SMS: ", 1)[1]
                answer = fake.answer(sms) if callable(fake.answer) else fake.answer
                if isinstance(answer, bytes):
                    return self._send(200, answer)
                content = answer if isinstance(answer, str) else json.dumps(answer, ensure_ascii=False)
                self._send(fake.status, json.dumps({"choices": [{"message": {"content": content}}]}).encode())
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()

"""Локальный HTTP-стаб страницы вакансии для нагрузочных тестов.

Отдаёт один и тот же HTML на любой путь, содержащий
/career.habr.com/vacancies/, поэтому JMeter может создавать уникальные URL
через query-параметры и получать новые записи в H2.
"""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HTML_FILE = ROOT / "src" / "test" / "resources" / "benchmark" / "habr-vacancy.html"


class StubHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/health"):
            self._send(200, b"OK", "text/plain; charset=utf-8")
            return

        if "/career.habr.com/vacancies/" not in self.path:
            self._send(404, b"Not found", "text/plain; charset=utf-8")
            return

        self._send(200, HTML_FILE.read_bytes(), "text/html; charset=utf-8")

    def _send(self, status, body, content_type):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8081)
    args = parser.parse_args()

    server = ThreadingHTTPServer(("127.0.0.1", args.port), StubHandler)
    print(f"Vacancy stub listening on http://127.0.0.1:{args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()

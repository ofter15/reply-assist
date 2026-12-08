"""Loopback-only browser interface for the Windows importer."""

from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import hmac
import json
import secrets
import webbrowser

from weflow_importer import PACKAGE_SUFFIX, ImporterError, export_file, json_bytes, select_contacts, summary


def make_server(source, catalog):
    page = Path(__file__).with_name("importer.html").read_bytes()
    token = secrets.token_urlsafe(32)
    downloads = Path.home() / "Downloads"
    if not downloads.is_dir():
        downloads = Path.home()
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    default_path = downloads / f"WeFlow-{stamp}{PACKAGE_SUFFIX}"

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            pass

        def send_body(self, status, content_type, body):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("Content-Security-Policy", "default-src 'none'; connect-src 'self'; "
                             "style-src 'unsafe-inline'; script-src 'nonce-" + token + "'; "
                             "frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
            self.end_headers()
            try:
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def send_json(self, status, data):
            self.send_body(status, "application/json; charset=utf-8", json_bytes(data))

        def do_GET(self):
            if self.headers.get("Host") != host:
                self.send_json(403, {"error": "仅允许本机访问。"})
            elif self.path != "/":
                self.send_json(404, {"error": "页面不存在。"})
            else:
                self.send_body(200, "text/html; charset=utf-8", page.replace(b"__NONCE__", token.encode()))

        def do_POST(self):
            request_token = self.headers.get("X-Wxreply-Token", "")
            if (self.headers.get("Host") != host or self.headers.get("Origin") != f"http://{host}"
                    or not request_token.isascii() or not hmac.compare_digest(request_token, token)):
                self.send_json(403, {"error": "请求未获授权，请重新打开本机界面。"})
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= 256 * 1024 or self.headers.get_content_type() != "application/json":
                    raise ValueError
                request = json.loads(self.rfile.read(size))
                if not isinstance(request, dict):
                    raise ValueError
                result = self.dispatch(request)
                self.send_json(200, result)
            except ImporterError as error:
                self.send_json(400, {"error": str(error)})
            except (UnicodeError, ValueError):
                self.send_json(400, {"error": "请求或源文件包含无法处理的数据。"})
            except (OSError, RuntimeError):
                self.send_json(400, {"error": "无法保存导入包。请检查输出位置、权限和磁盘空间。"})

        def dispatch(self, request):
            if self.path == "/api/contacts":
                return {**catalog.counts(), "defaultPath": str(default_path), "contacts": [
                    {"index": contact.index, "displayName": contact.display_name}
                    for contact in catalog.contacts.values()
                ]}
            if self.path == "/api/preview":
                index = request.get("index")
                if type(index) is not int:
                    raise ValueError
                contact, = select_contacts(catalog, [index])
                return summary(contact)
            if self.path == "/api/export":
                indices, filename = request.get("indices"), request.get("output")
                if (not isinstance(indices, list) or any(type(index) is not int for index in indices)
                        or not isinstance(filename, str) or not filename.strip()):
                    raise ValueError
                output = Path(filename.strip()).expanduser()
                if not output.is_absolute():
                    raise ImporterError("请输入完整的保存路径。")
                profiles = request.get("profiles", "")
                if not isinstance(profiles, str):
                    raise ValueError
                root = Path(profiles.strip()).expanduser() if profiles.strip() else None
                if root is not None and not root.is_absolute():
                    raise ImporterError("请输入针对化工作区的完整路径。")
                result = export_file(source, select_contacts(catalog, indices), output, profiles_root=root)
                return {**result, "output": str(output.resolve())}
            raise ImporterError("请求的操作不存在。")

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    host = f"127.0.0.1:{server.server_port}"
    return server


def run(source, catalog):
    with make_server(source, catalog) as server:
        url = f"http://127.0.0.1:{server.server_port}/"
        print(f"本机导入工具：{url}\n使用结束后，关闭此窗口或按 Ctrl+C。", flush=True)
        webbrowser.open(url)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass

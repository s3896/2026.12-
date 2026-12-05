"""Run against a disposable MySQL 8 instance and isolated Java/Nginx listeners."""
import argparse
import base64
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import http.cookiejar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import platform
import secrets
import shutil
import socket
import subprocess
import tempfile
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlencode, urlparse
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener
import uuid

ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"
ORDER_JAR = ROOT / "order-service/target/order-service-0.0.1-SNAPSHOT.jar"
STOCK_JAR = ROOT / "inventory-service/target/inventory-service-0.0.1-SNAPSHOT.jar"


def port():
    with socket.socket() as listener:
        listener.bind((HOST, 0))
        return listener.getsockname()[1]


def local(number):
    return f"http://{HOST}:{number}"


def retry(call, timeout=45):
    finish = time.monotonic() + timeout
    while time.monotonic() < finish:
        try:
            result = call()
        except (OSError, RuntimeError):
            result = None
        if result:
            return result
        time.sleep(.3)
    raise RuntimeError("等待服务、回补或状态更新超时")


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def spawn(stack, command, log, env=None, cwd=None):
    stream = stack.enter_context(log.open("wb"))
    process = subprocess.Popen(command, env=env, cwd=cwd, stdout=stream, stderr=subprocess.STDOUT)
    stack.callback(stop, process)
    return process


class Client:
    def __init__(self, origin):
        self.origin = origin
        self.cookies = http.cookiejar.CookieJar()
        self.http = build_opener(ProxyHandler({}), HTTPCookieProcessor(self.cookies))
        self.csrf = None

    def call(self, path, method="GET", body=None, headers=None, csrf=True):
        headers = dict(headers or {})
        if method == "POST" and csrf:
            if not self.csrf:
                self.csrf = self.expect("/api/auth/csrf", 200)[0]["token"]
            headers["X-CSRF-TOKEN"] = self.csrf
        if body is not None:
            headers.setdefault("Content-Type", "application/json")
            if not isinstance(body, bytes):
                body = json.dumps(body).encode()
        req = Request(self.origin + path, data=body, headers=headers, method=method)
        try:
            response = self.http.open(req, timeout=17)
        except HTTPError as error:
            response = error
        with response:
            raw = response.read()
            try:
                data = json.loads(raw)
            except (ValueError, UnicodeError):
                data = raw.decode(errors="replace")
            return response.code, data, response.headers

    def expect(self, path, code, **kwargs):
        status, data, headers = self.call(path, **kwargs)
        assert status == code, (path, status, data)
        return data, headers

    def login(self, name, password):
        data, _ = self.expect("/api/auth/login", 200, method="POST",
                              body={"username": name, "password": password})
        self.csrf = None
        return data


class FaultHandler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        self.forward("GET")

    def do_POST(self):
        self.forward("POST")

    def request_body(self):
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers.get("Content-Length", "0")))
        # Spring RestClient 可以分块发送 JSON。解码后 urllib 会按 Content-Length 转发。
        chunks = []
        while True:
            count = int(self.rfile.readline().split(b";", 1)[0], 16)
            if count == 0:
                while self.rfile.readline() not in (b"\r\n", b""):
                    pass
                return b"".join(chunks)
            chunks.append(self.rfile.read(count))
            self.rfile.read(2)

    def forward(self, method):
        body = self.request_body() if method == "POST" else None
        deduction = self.path == "/internal/inventory/deductions"
        release = self.path == "/internal/inventory/releases"
        fault = self.server.fault
        if (deduction and fault == "deduction-blocked") or (release and fault == "release-blocked"):
            self.send_error(503)
            self.server.blocked.set()
            return
        headers = {name: self.headers[name] for name in ("X-Inventory-Token", "X-Request-ID", "Content-Type", "traceparent")
                   if name in self.headers}
        status, data, _ = Client(self.server.upstream).call(self.path, method, body, headers, csrf=False)
        if deduction and fault == "drop-deduction" and status == 200:
            # 模拟库存已提交但 HTTP 回执丢失，随后暂停扣减请求，留出观察窗口。
            self.server.fault = "deduction-blocked"
            self.server.dropped.set()
            self.connection.shutdown(socket.SHUT_RDWR)
            self.close_connection = True
            return
        payload = data.encode() if isinstance(data, str) else json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def stock_sql(sku, count):
    return ("INSERT INTO inventory_db.products(product_id,name,price_cents,available_stock) "
            f"VALUES('{sku}','Acceptance item',5800,{count}) "
            f"ON DUPLICATE KEY UPDATE available_stock={count};")


def order(client, sku, key=None, **kwargs):
    return client.call("/api/orders", method="POST", body={"productId": sku, "quantity": 1},
                       headers={"Idempotency-Key": key or str(uuid.uuid4()), **kwargs.pop("headers", {})}, **kwargs)


def measure(origin, password, workers, iterations, sku, authenticated):
    clients = [Client(origin) for _ in range(workers)]
    if authenticated:
        for client in clients:
            client.login("buyer1", password)
            client.csrf = client.expect("/api/auth/csrf", 200)[0]["token"]

    def exercise(client):
        samples = []
        legacy = {} if authenticated else {"X-Demo-User": "demo-001"}
        for _ in range(iterations):
            for endpoint in ("products", "orders", "create"):
                start = time.perf_counter()
                try:
                    if endpoint == "create":
                        status, data, _ = order(client, sku, headers=legacy, csrf=authenticated)
                    else:
                        status, data, _ = client.call(f"/api/{endpoint}?page=1&size=20", headers=legacy)
                    if endpoint == "create" and status in (200, 201) and isinstance(data, dict):
                        category = {"PENDING_PAYMENT": "ok", "REJECTED": "rejected"}.get(data.get("status"),
                                                                                       "unexpected_order_state")
                    else:
                        category = "ok" if 200 <= status < 300 else "http_" + str(status)
                except OSError:
                    category = "transport_error"
                samples.append((endpoint, (time.perf_counter() - start) * 1000, category))
        return samples

    start = time.perf_counter()
    with ThreadPoolExecutor(max_workers=workers) as pool:
        samples = [row for batch in pool.map(exercise, clients) for row in batch]
    seconds = time.perf_counter() - start
    groups = {}
    for endpoint in ("products", "orders", "create"):
        values = [x for x in samples if x[0] == endpoint]
        ordered = sorted(v[1] for v in values)
        groups[endpoint] = {"p95_ms": round(ordered[math.ceil(.95 * len(ordered)) - 1], 2),
                            "outcomes": dict(Counter(v[2] for v in values))}
    return {"requests": len(samples), "concurrency": workers, "seconds": round(seconds, 3),
            "qps": round(len(samples) / seconds, 2), "login_included": False, "routes": groups}


def seed_history(sql, count):
    for start in range(0, count, 1000):
        rows = [
            f"('{uuid.uuid4()}','demo-001','seed-{n}','ACCEPTANCE-HISTORY','History test item',"
            "5800,1,5800,'PAID',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))"
            for n in range(start, min(start + 1000, count))
        ]
        sql("INSERT INTO order_db.orders(order_id,buyer_id,idempotency_key,product_id,product_name,unit_price_cents,"
            "quantity,amount_cents,status,expires_at,created_at,updated_at) VALUES " + ",".join(rows))


def verify_stock_contention(origin, password, workers, sql):
    sku = "ACCEPTANCE-BURST"
    sql(stock_sql(sku, 100))
    clients = [Client(origin) for _ in range(workers)]
    for client in clients:
        client.login("buyer1", password)
        client.csrf = client.expect("/api/auth/csrf", 200)[0]["token"]

    def batch(index):
        client = clients[index]
        return [order(client, sku) for _ in range(index, 200, workers)]

    with ThreadPoolExecutor(max_workers=workers) as threads:
        rows = [row for result in threads.map(batch, range(workers)) for row in result]
    states = Counter(item["status"] if status == 201 else f"HTTP_{status}" for status, item, _ in rows)
    ledgers = sql("SELECT result,COUNT(*) FROM inventory_db.inventory_operations "
                  f"WHERE product_id='{sku}' AND operation='DEDUCT' GROUP BY result ORDER BY result;")
    available = sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';")
    assert states == {"PENDING_PAYMENT": 100, "REJECTED": 100}, states
    assert ledgers.splitlines() == ["DEDUCTED\t100", "OUT_OF_STOCK\t100"] and available == "0", (ledgers, available)
    return {"orders": 200, "concurrency": workers, "states": dict(states), "stock_after": 0,
            "deducted_rows": 100, "out_of_stock_rows": 100}


def verify_accounts(gateway, vite, direct, password, sql):
    anon, buyer, other, admin = (Client(gateway) for _ in range(4))
    anon.expect("/api/orders", 401, headers={"X-Demo-User": "demo-001"})
    anon.expect("/api/orders", 401, method="POST", csrf=False, body={"productId": "SKU-1001", "quantity": 1})
    anon.expect("/api/auth/login", 403, method="POST", csrf=False, body={"username": "buyer1", "password": password})
    data, _ = anon.expect("/api/auth/login", 401, method="POST", body={"username": "buyer1", "password": "wrong"})
    assert data["code"] == "LOGIN_FAILED"
    assert buyer.login("buyer1", password)["userId"] == "demo-001"
    assert other.login("buyer2", password)["userId"] == "demo-002"
    assert admin.login("admin", password)["role"] == "ADMIN"
    buyer.expect("/api/admin/orders", 403, headers={"X-Role": "ADMIN"})
    assert admin.expect("/api/admin/orders?page=1&size=1", 200)[0]["size"] == 1
    own, _ = buyer.expect("/api/orders?page=1&size=20", 200)
    theirs, _ = other.expect("/api/orders?page=1&size=20", 200)
    assert own["total"] > 0 and theirs["total"] == 0
    for origin in (vite, direct):
        client = Client(origin)
        client.expect("/api/admin/orders", 401)
        assert client.login("admin", password)["role"] == "ADMIN"
        client.expect("/api/auth/me", 200)
        client.expect("/api/admin/orders", 200)
        client.expect("/api/auth/logout", 204, method="POST")
        client.expect("/api/auth/me", 401)
    buyer.expect("/api/orders", 403, method="POST", csrf=False, body={"productId": "SKU-1001", "quantity": 1})
    assert sql("SELECT COUNT(*) FROM order_db.mall_users WHERE password_hash LIKE '$2a$%';") == "3"
    return buyer, other


def exercise_faults(gateway, buyer, other, sql, fault_proxy):
    evidence = {}
    sku = "ACCEPTANCE-LAST"
    sql(stock_sql(sku, 1))
    clients = (buyer, other)
    for client in clients:
        client.csrf = client.expect("/api/auth/csrf", 200)[0]["token"]
    key = "acceptance-last-" + str(uuid.uuid4())
    with ThreadPoolExecutor(max_workers=2) as threads:
        results = list(threads.map(lambda c: order(c, sku, key), clients))
    assert all(status == 201 for status, _, _ in results), results
    assert sorted(item[1]["status"] for item in results) == ["PENDING_PAYMENT", "REJECTED"], results
    winner = next(i for i, row in enumerate(results) if row[1]["status"] == "PENDING_PAYMENT")
    won = results[winner][1]["orderId"]
    loser = clients[1 - winner]
    mine = clients[winner]
    status, current, _ = order(mine, sku, key)
    assert status == 200 and current["orderId"] == won
    base = f"/api/orders/{won}"
    loser.expect(base, 404, headers={"X-Demo-User": ("demo-001", "demo-002")[winner]})
    for tail in ("", "/query", "/refund"):
        loser.expect(base + "/payments/alipay" + tail, 404, method="POST")
    mine.expect(base + "/payments/alipay/refund", 409, method="POST")
    assert sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';") == "0"
    assert sql(f"SELECT COUNT(*) FROM inventory_db.inventory_operations WHERE product_id='{sku}' AND result='DEDUCTED';") == "1"
    evidence["last_item"] = {"winning_order": won, "request_id": results[winner][2].get("X-Request-ID"),
                             "stock_after": 0, "deduction_rows": 1}

    sku = "ACCEPTANCE-LOST"
    sql(stock_sql(sku, 2))
    fault_proxy.fault = "drop-deduction"
    status, pending, headers = order(buyer, sku)
    assert status == 201 and pending["status"] == "PENDING_STOCK" and fault_proxy.dropped.is_set(), pending
    oid = pending["orderId"]
    details = f"/api/orders/{oid}"
    assert sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';") == "1"
    fault_proxy.fault = ""
    retry(lambda: buyer.expect(details, 200)[0]["status"] == "PENDING_PAYMENT", timeout=65)
    assert sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';") == "1"
    assert sql(f"SELECT COUNT(*) FROM inventory_db.inventory_operations WHERE order_id='{oid}' AND result='DEDUCTED';") == "1"
    evidence["lost_deduction"] = {"order_id": oid, "request_id": headers.get("X-Request-ID"),
                                  "observed": ["PENDING_STOCK", "PENDING_PAYMENT"], "stock_before": 2,
                                  "stock_after": 1, "deduction_rows": 1}

    fault_proxy.blocked.clear()
    fault_proxy.fault = "release-blocked"
    sql(f"UPDATE order_db.orders SET expires_at=TIMESTAMPADD(SECOND,-15,UTC_TIMESTAMP(3)) WHERE order_id='{oid}';")
    retry(lambda: buyer.expect(details, 200)[0]["status"] == "PENDING_RELEASE")
    assert fault_proxy.blocked.wait(15)
    assert sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';") == "1"
    fault_proxy.fault = ""
    retry(lambda: buyer.expect(details, 200)[0]["status"] == "CANCELLED", timeout=60)
    confirmed, finish = buyer.expect(details, 200)
    assert confirmed["cancelReason"] == "PAYMENT_TIMEOUT"
    assert sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}';") == "2"
    assert sql(f"SELECT COUNT(*) FROM inventory_db.inventory_operations WHERE order_id='{oid}' AND result='RELEASED';") == "1"
    evidence["release_unavailable"] = {"order_id": oid, "request_id": finish.get("X-Request-ID"),
                                       "observed": ["PENDING_RELEASE", "CANCELLED"], "stock_before": 1,
                                       "stock_after": 2, "release_rows": 1}
    return evidence


def verify_account_updates(origin, password, sql):
    client, old_session = Client(origin), Client(origin)
    login = "buyer2"
    renamed = "buyer2-a"
    new_password = secrets.token_hex(4)
    profile = client.login(login, password)
    assert profile["username"] == login and profile["userId"] == "demo-002"
    old_session.login(login, password)
    assert client.expect("/api/auth/username", 400, method="POST",
                         body={"username": renamed + "9", "currentPassword": password})[0]["code"] == "INVALID_USERNAME"
    assert client.expect("/api/auth/username", 400, method="POST",
                         body={"username": renamed, "currentPassword": "wrong"})[0]["code"] == "CURRENT_PASSWORD_WRONG"
    client.expect("/api/auth/username", 409, method="POST", body={"username": "buyer1", "currentPassword": password})
    renamed_profile, _ = client.expect("/api/auth/username", 200, method="POST",
                                       body={"username": renamed, "currentPassword": password})
    assert renamed_profile["username"] == renamed and renamed_profile["userId"] == profile["userId"]
    assert client.expect("/api/auth/me", 200)[0]["username"] == renamed
    old_session.expect("/api/auth/me", 401)
    old_session.expect("/api/orders", 401)
    client.csrf = None
    assert client.expect("/api/auth/password", 400, method="POST",
                         body={"currentPassword": password, "newPassword": new_password[:7]})[0]["code"] == "INVALID_NEW_PASSWORD"
    other_session = Client(origin)
    other_session.login(renamed, password)
    client.expect("/api/auth/password", 403, method="POST", csrf=False,
                  body={"currentPassword": password, "newPassword": new_password})
    client.expect("/api/auth/password", 204, method="POST",
                  body={"currentPassword": password, "newPassword": new_password})
    client.expect("/api/auth/me", 401)
    other_session.expect("/api/auth/me", 401)
    fresh = Client(origin)
    fresh.expect("/api/auth/login", 401, method="POST", body={"username": renamed, "password": password})
    assert fresh.login(renamed, new_password)["userId"] == profile["userId"]
    assert sql("SELECT credentials_version FROM order_db.mall_users WHERE user_id='demo-002';") == "2"
    return "Validated credentials, unique username, stable userId and stale session invalidation"


def signed_payment(gateway, buyer, sql, openssl, keys, sequence=1):
    sku = f"ACCEPTANCE-PAY-{sequence}"
    sql(stock_sql(sku, 1))
    status, placed, headers = order(buyer, sku)
    assert status == 201 and placed["status"] == "PENDING_PAYMENT", placed
    oid = placed["orderId"]
    endpoint = f"/api/orders/{oid}/payments/alipay"
    checkout, _ = buyer.expect(endpoint, 200, method="POST")
    assert "openapi-sandbox" in checkout["paymentUrl"]
    notify_paid(gateway, oid, "58.00", f"20261204{sequence:04d}", openssl, keys)
    assert buyer.expect(endpoint + "/query", 200, method="POST")[0]["status"] == "PAID"
    return {"order_id": oid, "request_id": headers.get("X-Request-ID"), "verified_signed_test_notification": True}


def notify_paid(gateway, oid, amount, trade_no, openssl, keys):
    fields = {"app_id": "12345", "seller_id": "2088000000000001", "out_trade_no": oid.replace("-", ""),
              "trade_no": trade_no, "trade_status": "TRADE_SUCCESS", "total_amount": amount}
    content = "&".join(f"{k}={v}" for k, v in sorted(fields.items())).encode()
    signed = subprocess.run([openssl, "dgst", "-sha256", "-sign", str(keys)], input=content, capture_output=True, check=True)
    fields.update(sign=base64.b64encode(signed.stdout).decode(), sign_type="RSA2")
    anon = Client(gateway)
    path = "/api/payments/alipay/notify"
    args = {"method": "POST", "headers": {"Content-Type": "application/x-www-form-urlencoded"}, "csrf": False}
    assert anon.expect(path, 200, body=urlencode({**fields, "total_amount": "1.00"}).encode(), **args)[0] == "failure"
    for _ in range(2):
        assert anon.expect(path, 200, body=urlencode(fields).encode(), **args)[0] == "success"


def verify_combined_checkout(gateway, buyer, sql, openssl, keys, stock_port, token):
    first, second = "CART-CASE-A", "CART-CASE-B"
    for sku in (first, second):
        sql(stock_sql(sku, 5))
    lines = [{"productId": first, "quantity": 2}, {"productId": second, "quantity": 1}]

    def checkout(items, key, code):
        return buyer.expect("/api/orders", code, method="POST", body={"items": items},
                            headers={"Idempotency-Key": key})[0]

    def stocks():
        return [int(sql(f"SELECT available_stock FROM inventory_db.products WHERE product_id='{sku}'"))
                for sku in (first, second)]

    single = checkout([lines[1]], str(uuid.uuid4()), 201)
    assert single["status"] == "PENDING_PAYMENT" and single["amountCents"] == 5800 and single["itemCount"] == 1
    assert stocks() == [5, 4]
    key = str(uuid.uuid4())
    combined = checkout(lines, key, 201)
    oid = combined["orderId"]
    assert combined["status"] == "PENDING_PAYMENT" and combined["amountCents"] == 17400 and combined["itemCount"] == 2
    assert [item["quantity"] for item in combined["items"]] == [2, 1]
    assert checkout(lines[::-1], key, 200)["orderId"] == oid
    checkout([lines[0]], key, 409)
    checkout([lines[0], lines[0]], str(uuid.uuid4()), 400)
    assert stocks() == [3, 3]
    path = f"/api/orders/{oid}/payments/alipay"
    link = buyer.expect(path, 200, method="POST")[0]["paymentUrl"]
    checkout_request = json.loads(parse_qs(urlparse(link).query)["biz_content"][0])
    assert checkout_request["total_amount"] == "174.00"
    notify_paid(gateway, oid, "174.00", "202612040003", openssl, keys)
    assert buyer.expect(path + "/query", 200, method="POST")[0]["status"] == "PAID"
    assert sql(f"SELECT COUNT(*) FROM order_db.alipay_sandbox_payments WHERE order_id='{oid}'") == "1"
    assert Client(gateway).call("/internal/inventory/batch-deductions", method="POST", csrf=False)[0] == 404
    stock = Client(local(stock_port))
    command = {"orderId": oid, "items": lines}
    stock.expect("/internal/inventory/batch-deductions", 401, body=command, method="POST", csrf=False)
    stock.expect("/internal/inventory/batch-deductions", 200, body=command, method="POST", csrf=False,
                 headers={"X-Inventory-Token": token})
    assert stocks() == [3, 3]

    too_many = [lines[0], {**lines[1], "quantity": 4}]
    rejected = checkout(too_many, str(uuid.uuid4()), 201)
    assert rejected["status"] == "REJECTED" and stocks() == [3, 3]

    expiring = checkout(lines, str(uuid.uuid4()), 201)["orderId"]
    assert stocks() == [1, 2]
    sql(f"UPDATE order_db.orders SET expires_at=TIMESTAMPADD(MINUTE,-1,UTC_TIMESTAMP(3)) WHERE order_id='{expiring}'")
    retry(lambda: buyer.expect(f"/api/orders/{expiring}", 200)[0]["status"] == "CANCELLED", timeout=24)
    assert stocks() == [3, 3]
    stock.expect("/internal/inventory/batch-releases", 200, body={"orderId": expiring, "items": lines},
                 method="POST", csrf=False, headers={"X-Inventory-Token": token})
    assert stocks() == [3, 3]
    return {"payment_cents": 17400, "single": single["orderId"], "combined": oid, "timeout_released": expiring,
            "atomic_out_of_stock": True, "replayed_release": True}


def verify_cart_page(origin, browser_exe, password, width):
    from playwright.sync_api import expect, sync_playwright
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=str(browser_exe.resolve()), args=["--no-proxy-server"])
        page = browser.new_page(viewport={"width": width, "height": 850})
        page.goto(origin + "/")
        page.get_by_label("用户名").fill("buyer1")
        page.get_by_label("密码", exact=True).fill(password)
        page.get_by_role("button", name="登录", exact=True).click()
        for product in ("手冲细口壶", "玻璃滤杯", "陶瓷咖啡杯"):
            page.get_by_role("button", name=f"查看详情：{product}", exact=True).click()
            page.get_by_role("button", name="加入购物车", exact=True).click()
            expect(page.get_by_role("link", name="去购物车结算")).to_be_visible()
            page.get_by_role("button", name="继续购物", exact=True).click()
        page.locator('[data-nav="cart"]').click()
        expect(page.locator(".cart-row")).to_have_count(3)
        page.reload()
        expect(page.locator(".cart-row")).to_have_count(3)
        assert page.evaluate("document.documentElement.scrollWidth") == width
        rows = page.locator(".cart-row")
        expect(page.locator(".cart-count")).to_have_text("3")
        first = rows.filter(has_text="手冲细口壶")
        first.get_by_role("button", name="增加手冲细口壶数量").click()
        expect(page.locator(".cart-count")).to_have_text("3")
        first.get_by_role("button", name="减少手冲细口壶数量").click()
        page.locator(".cart-columns input").uncheck()
        first.get_by_role("checkbox").check()
        page.get_by_role("button", name="去结算", exact=True).click()
        dialog = page.locator("dialog")
        expect(dialog.locator(".order-summary strong")).to_contain_text("168.00")
        expect(dialog.get_by_role("button", name="支付宝沙箱支付")).to_be_visible()
        page.keyboard.press("Escape")
        expect(page.locator(".cart-row")).to_have_count(2)
        page.locator(".cart-columns input").check()
        cart_checkout = page.get_by_role("button", name="合并结算", exact=True)
        expect(cart_checkout).to_be_visible()
        # 订单服务已接受后丢掉首次响应，刷新后应沿用原幂等键恢复同一订单。
        requests = []
        def drop_after_commit(route):
            response = route.fetch()
            requests.append((route.request.headers["idempotency-key"], response.json()["orderId"]))
            if len(requests) == 1:
                route.abort()
            else:
                route.fulfill(response=response)
        page.route("**/api/orders", drop_after_commit)
        cart_checkout.click()
        expect(page.get_by_role("button", name="重试本次结算", exact=True)).to_be_enabled()
        page.reload()
        page.get_by_role("button", name="重试本次结算", exact=True).click()
        expect(dialog.locator(".order-items li")).to_have_count(2)
        expect(dialog.locator(".order-summary strong")).to_contain_text("126.00")
        assert requests[0] == requests[1]
        page.keyboard.press("Escape")
        expect(page.locator(".cart-row")).to_have_count(0)
        browser.close()


def verify_refund_review(gateway, vite, buyer, sql, openssl, provider, password, first_order, browser_exe):
    admin = Client(vite)
    admin.login("admin", password)
    for oid, decision, expected in (
        (first_order, "APPROVED", "REFUNDING"),
        (signed_payment(gateway, buyer, sql, openssl, provider, 2)["order_id"], "REJECTED", "REFUND_REJECTED"),
    ):
        request = f"/api/orders/{oid}/payments/alipay/refund"
        review = f"/api/admin/orders/{oid}/refund-review"
        body = {"decision": decision}
        assert buyer.expect(request, 202, method="POST")[0]["status"] == "REFUND_PENDING"
        assert sql(f"SELECT attempts, next_attempt_at IS NULL FROM order_db.alipay_sandbox_refunds WHERE order_id='{oid}';") == "0\t1"
        pending = admin.expect("/api/admin/orders?refundPending=true", 200)[0]
        assert [row["orderId"] for row in pending["items"]] == [oid]
        buyer.expect(review, 403, method="POST", body=body)
        admin.expect(review, 403, method="POST", body=body, csrf=False)
        if browser_exe:
            verify_review_page(gateway if decision == "APPROVED" else vite, browser_exe, password, decision)
        for _ in range(2):
            assert admin.expect(review, 200, method="POST", body=body)[0]["status"] == expected
        opposite = "REJECTED" if decision == "APPROVED" else "APPROVED"
        admin.expect(review, 409, method="POST", body={"decision": opposite})
        assert buyer.expect(f"/api/orders/{oid}", 200)[0]["status"] == expected
        queued = 0 if decision == "APPROVED" else 1
        assert sql(f"SELECT reviewed_by, review_decision, next_attempt_at IS NULL FROM order_db.alipay_sandbox_refunds WHERE order_id='{oid}';") == f"admin-001\t{decision}\t{queued}"
        assert admin.expect("/api/admin/orders?refundPending=true", 200)[0]["total"] == 0
        assert sql(f"SELECT COUNT(*) FROM inventory_db.inventory_operations WHERE order_id='{oid}' AND operation='RELEASE';") == "0"
    refunds = [buyer.expect(f"/api/orders?refundOnly=true&page={page}&size=1", 200)[0] for page in (1, 2)]
    assert all(result["total"] == 2 and len(result["items"]) == 1 for result in refunds)
    assert {result["items"][0]["status"] for result in refunds} == {"REFUNDING", "REFUND_REJECTED"}
    other = Client(gateway)
    other.login("buyer2", password)
    assert other.expect("/api/orders?refundOnly=true", 200)[0]["total"] == 0
    return "Real MySQL: approval, rejection, idempotency, role guard, CSRF and scheduling eligibility verified"


def verify_review_page(origin, browser_exe, password, decision):
    from playwright.sync_api import expect, sync_playwright
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=str(browser_exe.resolve()), args=["--no-proxy-server"])
        page = browser.new_page(viewport={"width": 390, "height": 844})
        page.goto(origin + "/")
        page.get_by_label("用户名").fill("admin")
        page.get_by_label("密码", exact=True).fill(password)
        page.get_by_role("button", name="登录", exact=True).click()
        page.get_by_role("button", name="待审核退款").click()
        page.once("dialog", lambda dialog: dialog.accept())
        action = "通过退款" if decision == "APPROVED" else "驳回"
        page.get_by_role("button", name=action, exact=True).click()
        expect(page.get_by_text("暂无待审核的退款申请。")).to_be_visible()
        browser.close()


def verify_pages(gateway, vite, browser_exe, password):
    from playwright.sync_api import expect, sync_playwright
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=str(browser_exe.resolve()), args=["--no-proxy-server"])
        for origin in (gateway, vite):
            with browser.new_context() as context:
                page = context.new_page()
                page.goto(origin + "/")
                expect(page.get_by_role("heading", name="登录商城")).to_be_visible(timeout=12000)
                expect(page).to_have_url(origin + "/#login")
                page.goto(origin + "/#orders")
                expect(page.get_by_role("heading", name="登录商城")).to_be_visible(timeout=12000)
                page.get_by_label("用户名").fill("buyer1")
                page.get_by_label("密码", exact=True).fill(password)
                page.get_by_role("button", name="登录", exact=True).click()
                expect(page.get_by_role("heading", name="我的订单")).to_be_visible()
                page.reload()
                expect(page.get_by_text("demo-001", exact=True)).to_be_visible()
                page.goto(origin + "/#admin")
                expect(page.get_by_text("当前账号没有管理订单的权限。")).to_be_visible()
                page.get_by_role("button", name="退出").click()
                expect(page.get_by_role("heading", name="登录商城")).to_be_visible()
                page.get_by_label("用户名").fill("admin")
                page.get_by_label("密码", exact=True).fill(password)
                page.get_by_role("button", name="登录", exact=True).click()
                expect(page).to_have_url(origin + "/#admin")
                expect(page.locator(".admin-orders-table tbody tr").first).to_be_visible()
                page.get_by_role("button", name="下一页").click()
                expect(page.get_by_text("第 2 页", exact=False)).to_be_visible()
        browser.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-home", required=True, type=Path)
    parser.add_argument("--nginx", required=True, type=Path)
    parser.add_argument("--openssl", default="openssl")
    parser.add_argument("--browser-exe", type=Path, help="Optional Playwright test in installed Chromium/Edge")
    parser.add_argument("--baseline-jar", type=Path)
    parser.add_argument("--baseline-version", default="unspecified")
    parser.add_argument("--gateway-port", type=int, default=0)
    parser.add_argument("--workers", type=int, default=12)
    parser.add_argument("--iterations", type=int, default=12)
    parser.add_argument("--seed-orders", type=int, default=300)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--logs", type=Path, help="Keep logs before removing the isolated runtime")
    args = parser.parse_args()
    assert min(args.workers, args.iterations, args.seed_orders) > 0
    suffix = ".exe" if os.name == "nt" else ""
    mysql_bin = args.mysql_home.resolve() / "bin"
    mysql = str(mysql_bin / ("mysql" + suffix))
    mysqld = str(mysql_bin / ("mysqld" + suffix))
    nginx = args.nginx.resolve()
    openssl = str(Path(args.openssl).resolve()) if Path(args.openssl).exists() else args.openssl
    with tempfile.TemporaryDirectory(prefix="mall-acceptance-", ignore_cleanup_errors=True) as tmp, ExitStack() as stack:
        folder = Path(tmp)
        if args.logs:
            args.logs.mkdir(parents=True, exist_ok=True)

            def keep_logs():
                for path in list(folder.glob("*.log")) + list((folder / "logs").glob("*.log")):
                    shutil.copyfile(path, args.logs / path.name)
            stack.callback(keep_logs)
        mysql_port, order_port, stock_port, vite_port = (port() for _ in range(4))
        gateway_port = args.gateway_port or port()
        base = [mysqld, "--no-defaults", "--basedir=" + str(args.mysql_home.resolve()), "--datadir=" + str(folder / "mysql")]
        with (folder / "mysql-init.log").open("wb") as log:
            subprocess.run(base + ["--initialize-insecure"], stdout=log, stderr=log, check=True)
        spawn(stack, base + [f"--bind-address={HOST}", f"--port={mysql_port}", "--mysqlx=OFF", "--skip-log-bin"],
              folder / "mysql.log")
        cli = [mysql, "--no-defaults", "--protocol=TCP", f"--host={HOST}", f"--port={mysql_port}",
               "--user=root", "--default-character-set=utf8mb4", "--batch", "--skip-column-names"]

        def sql(statement):
            clean_env = {**os.environ, "MYSQL_TEST_LOGIN_FILE": str(folder / "unused-login.cnf")}
            clean_env.pop("MYSQL_PWD", None)
            result = subprocess.run(cli, input=statement.encode(), capture_output=True, env=clean_env)
            if result.returncode:
                raise RuntimeError(result.stderr.decode(errors="replace"))
            return result.stdout.decode().strip()

        retry(lambda: sql("SELECT 1"))
        # Windows MySQL 有后台写线程，先用正常关闭等待它释放文件。
        stack.callback(lambda: sql("SHUTDOWN;"))
        pwd = secrets.token_urlsafe(20)
        db_pwd = secrets.token_hex(15)
        token = secrets.token_hex(24)
        sql("CREATE DATABASE order_db; CREATE DATABASE inventory_db;")
        schemas = ("order-service/db/init.sql", "inventory-service/db/init.sql", "inventory-service/db/seed.sql")
        init = [(ROOT / path).read_text(encoding="utf-8") for path in schemas]
        # 验证空库建表能创建用户表。另用同一个隔离实例模拟旧库缺少用户表，再走升级。
        for statement in init:
            sql(statement)
        assert sql("SELECT COUNT(*) FROM order_db.mall_users;") == "0"
        sql("DROP TABLE order_db.mall_users;")
        seed_history(sql, args.seed_orders)
        migration = (ROOT / "order-service/db/migrate-mall-users.sql").read_text(encoding="utf-8")
        sql(migration)
        sql(migration)
        sql((ROOT / "order-service/db/migrate-account-profile.sql").read_text(encoding="utf-8"))
        assert sql("SELECT COUNT(*) FROM order_db.orders WHERE buyer_id='demo-001';") == str(args.seed_orders)
        for account, db in (("order_app", "order_db"), ("inventory_app", "inventory_db")):
            qualified = f"'{account}'@'{HOST}'"
            sql(f"CREATE USER {qualified} IDENTIFIED BY '{db_pwd}'; GRANT SELECT,INSERT,UPDATE,DELETE ON {db}.* TO {qualified};")
        default_env = {**os.environ, "INVENTORY_INTERNAL_TOKEN": token, "MALL_TRACING_EXPORT": "false",
                       "ORDER_BIND_ADDRESS": HOST, "INVENTORY_BIND_ADDRESS": HOST}
        spawn(stack, ["java", "-jar", str(STOCK_JAR), f"--server.port={stock_port}"], folder / "inventory.log",
              {**default_env, "INVENTORY_DB_URL": f"jdbc:mysql://{HOST}:{mysql_port}/inventory_db",
               "INVENTORY_DB_USER": "inventory_app", "INVENTORY_DB_PASSWORD": db_pwd})
        proxy = ThreadingHTTPServer((HOST, 0), FaultHandler)
        proxy.upstream, proxy.fault = local(stock_port), ""
        proxy.dropped, proxy.blocked = threading.Event(), threading.Event()
        threading.Thread(target=proxy.serve_forever, daemon=True).start()

        def stop_proxy():
            proxy.shutdown()
            proxy.server_close()
        stack.callback(stop_proxy)
        merchant, provider, pub = (folder / n for n in ("merchant.pem", "provider.pem", "provider.pub.pem"))
        for key in (merchant, provider):
            subprocess.run([openssl, "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", str(key)],
                           check=True, capture_output=True)
        subprocess.run([openssl, "pkey", "-in", str(provider), "-pubout", "-out", str(pub)], check=True, capture_output=True)
        shared = {**default_env, "ORDER_DB_URL": f"jdbc:mysql://{HOST}:{mysql_port}/order_db",
                  "ORDER_DB_USER": "order_app", "ORDER_DB_PASSWORD": db_pwd,
                  "INVENTORY_BASE_URL": local(stock_port),
                  "ALIPAY_SANDBOX_ENABLED": "true", "ALIPAY_SANDBOX_ORDER_TIMEOUT_ENABLED": "true",
                  # Verify queue admission without sending the synthetic payment to the provider.
                  "ALIPAY_SANDBOX_REFUND_DELAY_MS": "600000",
                  "ALIPAY_SANDBOX_APP_ID": "12345", "ALIPAY_SANDBOX_SELLER_ID": "2088000000000001",
                  "ALIPAY_SANDBOX_NOTIFY_URL": "https://sandbox.example.test/api/payments/alipay/notify",
                  "ALIPAY_SANDBOX_PRIVATE_KEY_FILE": str(merchant), "ALIPAY_SANDBOX_PUBLIC_KEY_FILE": str(pub),
                  "MALL_SESSION_SECURE": "false", "MALL_AUTH_BOOTSTRAP": "true",
                  "MALL_BUYER1_PASSWORD": pwd, "MALL_BUYER2_PASSWORD": pwd, "MALL_ADMIN_PASSWORD": pwd}
        retry(lambda: Client(local(stock_port)).call("/actuator/health/readiness")[0] == 200)
        for name in ("conf", "logs", "temp", "web"):
            (folder / name).mkdir()
        shutil.copytree(ROOT / "frontend/dist", folder / "web", dirs_exist_ok=True)
        shutil.copyfile(nginx.parent / "conf/mime.types", folder / "conf/mime.types")
        conf = (ROOT / "gateway/nginx/nginx.conf").read_text(encoding="utf-8")
        for current, override in ((8088, gateway_port), (8081, order_port), (8083, stock_port)):
            conf = conf.replace(f"{HOST}:{current}", f"{HOST}:{override}")
        if os.name != "nt":
            conf = "daemon off;\n" + conf
        (folder / "conf/nginx.conf").write_text(conf, encoding="utf-8")
        # -p uses an isolated prefix, never the running gateway's PID/configuration.
        nginx_cmd = [str(nginx), "-p", folder.as_posix() + "/", "-c", "conf/nginx.conf"]
        subprocess.run(nginx_cmd + ["-t"], check=True)
        spawn(stack, nginx_cmd, folder / "nginx.stdout.log", cwd=nginx.parent)
        stack.callback(lambda: subprocess.run(nginx_cmd + ["-s", "quit"], cwd=nginx.parent, capture_output=True))
        gateway, vite, direct = local(gateway_port), local(vite_port), local(order_port)
        sku = "ACCEPTANCE-LOAD"
        sql(stock_sql(sku, args.iterations * args.workers + 10))
        evidence = {"machine": platform.platform(), "cpus": os.cpu_count(),
                    "mysql": sql("SELECT VERSION()"), "gateway_port": gateway_port, "seed_orders": args.seed_orders}
        if args.baseline_jar:
            legacy = spawn(stack, ["java", "-jar", str(args.baseline_jar.resolve()), f"--server.port={order_port}"],
                           folder / "baseline.log", shared)
            retry(lambda: Client(direct).call("/api/orders/ping")[0] == 200)
            evidence["baseline"] = {"version": args.baseline_version,
                                    **measure(gateway, pwd, args.workers, args.iterations, sku, False)}
            stop(legacy)
            # 只清理刚才在独立实例中生成的基线数据，为复测使用同一初始数据量。
            sql(f"DELETE FROM order_db.orders WHERE product_id='{sku}';"
                f"DELETE FROM inventory_db.inventory_operations WHERE product_id='{sku}';" + stock_sql(sku, args.iterations * args.workers + 10))
        app = spawn(stack, ["java", "-jar", str(ORDER_JAR), f"--server.port={order_port}"], folder / "order.log", shared)
        retry(lambda: Client(direct).call("/actuator/health/readiness")[0] == 200)
        spawn(stack, ["node", "dev-server.mjs"], folder / "vite.log", cwd=ROOT / "frontend",
              env={**os.environ, "FRONTEND_PORT": str(vite_port), "ORDER_URL": direct,
                   "INVENTORY_URL": local(stock_port), "GATEWAY_URL": ""})
        retry(lambda: Client(vite).call("/api/auth/csrf")[0] == 200)
        evidence["authenticated"] = measure(gateway, pwd, args.workers, args.iterations, sku, True)
        buyer, other = verify_accounts(gateway, vite, direct, pwd, sql)
        evidence["stock_contention"] = verify_stock_contention(gateway, pwd, args.workers, sql)
        evidence["auth"] = "401/403/404, real login/logout, CSRF and old buyer ownership verified"
        evidence["combined_checkout"] = verify_combined_checkout(gateway, buyer, sql, openssl, provider, stock_port, token)
        if args.browser_exe:
            verify_pages(gateway, vite, args.browser_exe, pwd)
            sql("INSERT INTO inventory_db.products(product_id,name,price_cents,available_stock) VALUES"
                "('SKU-1002','玻璃滤杯',6800,12),('SKU-1003','陶瓷咖啡杯',5800,12);")
            verify_cart_page(gateway, args.browser_exe, pwd, 1366)
            verify_cart_page(vite, args.browser_exe, pwd, 390)
            evidence["browser"] = "Nginx and Vite login, refresh, USER rejection, ADMIN pagination and logout verified"
        metrics, _ = Client(direct).expect("/actuator/prometheus", 200)
        # 干净的压测直连库存。单独重启订单进程，把故障代理只接入故障演练。
        stop(app)
        spawn(stack, ["java", "-jar", str(ORDER_JAR), f"--server.port={order_port}"], folder / "order-faults.log",
              {**shared, "INVENTORY_BASE_URL": local(proxy.server_port), "MALL_AUTH_BOOTSTRAP": "false"})
        retry(lambda: Client(direct).call("/actuator/health/readiness")[0] == 200)
        buyer, other = Client(gateway), Client(gateway)
        buyer.login("buyer1", pwd)
        other.login("buyer2", pwd)
        evidence["faults"] = exercise_faults(gateway, buyer, other, sql, proxy)
        evidence["payment"] = signed_payment(gateway, buyer, sql, openssl, provider)
        evidence["refund_review"] = verify_refund_review(gateway, vite, buyer, sql, openssl, provider, pwd,
                                                         evidence["payment"]["order_id"], args.browser_exe)
        evidence["account_updates"] = verify_account_updates(gateway, pwd, sql)
        assert "http_server_requests_seconds_count" in metrics
        Client(gateway).expect("/actuator/prometheus", 404)
        evidence["prometheus_sample"] = next(line for line in metrics.splitlines()
            if line.startswith("http_server_requests_seconds_count{") and 'uri="/api/orders"' in line and 'method="POST"' in line
            and 'status="201"' in line)
        args.output.write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(args.output)


if __name__ == "__main__":
    main()

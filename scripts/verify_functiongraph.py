"""在独立的本机课程样例上核验采购和两次手动提醒。脚本不会启动应用或重置数据。

真实模式先确认云端免费额度和回调目标，再运行
    python3 -B scripts/verify_functiongraph.py --port 8080
仅演练模拟流程时运行
    python3 -B scripts/verify_functiongraph.py --port 8080 --allow-mock

三个样例账号共用 SEED_DEFAULT_PASSWORD，未设置时使用课程演示默认值。
运行会留下已归还的借阅、版本变化、提醒和审计记录。再次验收请换用全新样例。
"""
import argparse
import json
import os
import sys
import time
import uuid
from http.cookiejar import CookieJar
from urllib.error import HTTPError
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, ProxyHandler, Request, build_opener

TODAY = "2026-11-20"
LOANS = "/api/circulation/loans"
CHECKOUT = "/api/circulation/checkout"
CHECKIN = "/api/circulation/checkin"


class Failure(Exception):
    pass


def require(condition, message):
    if not condition:
        raise Failure(message)


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise Failure("演示应用返回重定向，已拒绝跟随")


class Session:
    def __init__(self, port):
        self.base = f"http://127.0.0.1:{port}"
        self.http = build_opener(ProxyHandler({}), NoRedirect(), HTTPCookieProcessor(CookieJar()))

    def call(self, path, body=None):
        req = Request(self.base + path)
        if body is not None:
            req.data = json.dumps(body).encode()
            req.add_header("Content-Type", "application/json")
            req.add_header("X-CSRF-Token", self.csrf)
        try:
            with self.http.open(req, timeout=16) as response:
                require(response.status == 200, "应用未返回 HTTP 200")
                return json.load(response)
        except HTTPError as error:
            error.close()
            raise Failure(f"应用返回 HTTP {error.code}，请核查当前步骤和应用日志") from None
        except (OSError, ValueError):
            raise Failure("请求超时、连接失败或应用未返回有效 JSON") from None

    def login(self, name, role):
        self.csrf = self.call("/api/auth/csrf")["csrf_token"]
        password = os.environ.get("SEED_DEFAULT_PASSWORD", "CampusLib#2026")
        user = self.call("/api/auth/login", dict(loginName=name, password=password))
        require(user["login_name"] == name and user["role"] == role, "样例账号或角色不符")
        self.csrf, self.user_id = user["csrf_token"], user["user_id"]
        return self


def health(client, mock, needed):
    data = client.call("/health")
    require(data["status"] == "ok" and data["database"]["ok"] is True, "数据库未就绪")
    dataset, clock, cloud = data["dataset"], data["clock"], data["cloud"]
    require(dataset["seeded"] is True and dataset["version"] == TODAY + "-v1"
            and dataset["book_count"] == 15, "需要已初始化的独立 15 种书课程样例")
    require(clock["experimental_enabled"] is True and clock["sim_date"] == TODAY,
            "需要启用实验时钟并设置模拟日期 2026-11-20")
    require(cloud["mock_mode"] is mock, "云模式不符，真实模式不加参数，模拟模式须加 --allow-mock")
    limit, used, remaining = cloud["monthly_limit"], cloud["used"], cloud["remaining"]
    require(all(type(v) is int and v >= 0 for v in (limit, used, remaining))
            and remaining == limit - used, "应用预算计数异常")
    # 首次采购查询可能同时刷新全部 15 个书目。模拟调用不扣预算，但额度耗尽也会拦截刷新。
    minimum = min(1, needed) if mock else needed
    require(remaining >= minimum and (not minimum or cloud["exhausted"] is False),
            f"应用预算不足，当前步骤至少需要剩余 {minimum} 次")
    return used, remaining


def book115(data):
    rows = [row for row in data["items"] if row["book_id"] == 115]
    require(len(rows) == 1, "未找到唯一的 115 号书")
    return rows[0]


def purchase(buyer, version, available, quantity):
    print(f"核对 115 号书版本 {version} 的采购建议")
    deadline = time.monotonic() + 25
    while True:
        data = buyer.call("/api/purchase/suggestions")
        row = book115(data)
        require(row["version"] == version and row["available_count"] == available
                and row["reservation_count"] == 3, "书目版本、库存或预约人数不符")
        require(all(item["sync_state"] != "unavailable" for item in data["items"]),
                "采购刷新不可用，请检查函数配置、超时和剩余额度")
        if data["status"] == "ok" and row["sync_state"] == "ok":
            require(row["suggested_qty"] == quantity and row["computed_at"], "采购量或计算时间异常")
            print(f"version={version} available={available} reservations=3 suggested_qty={quantity}")
            return
        require(data["status"] == "pending_sync" and time.monotonic() < deadline, "采购同步未完成")
        time.sleep(0.4)


def return_loan(student, loan_id):
    payload = dict(loanId=loan_id, requestId=str(uuid.uuid4()))
    try:
        result = student.call(CHECKIN, payload)
    except Failure:
        result = student.call(CHECKIN, payload)  # 使用同一回执标识，避免重复归还。
    require(result["loan_id"] == loan_id and result["book_id"] == 115 and result["returned_on"] == TODAY
            and result["available_count"] == 1 and result["version"] == 3, "归还回执不符")
    print("本轮 115 号书已归还，库存恢复为 1")


def circulate(student, buyer):
    checkout = dict(bookId=115, requestId=str(uuid.uuid4()))
    loan_id = None
    try:
        receipt = student.call(CHECKOUT, checkout)
        require(receipt["student_id"] == student.user_id and receipt["book_id"] == 115
                and type(receipt["loan_id"]) is int and receipt["loan_id"] > 0, "无法确认本轮借阅归属")
        loan_id = receipt["loan_id"]
        require(receipt["borrowed_on"] == TODAY and receipt["available_count"] == 0
                and receipt["version"] == 2, "借出回执不符")
        purchase(buyer, 2, 0, 3)
    finally:
        try:
            if loan_id is None:
                # 借出可能已提交但响应丢失。仅在存在唯一新在借记录且原请求回执匹配时归还。
                active = [r["loan_id"] for r in student.call(LOANS) if r["book_id"] == 115
                          and r["student_id"] == student.user_id and r["returned_on"] is None]
                if active:
                    require(len(active) == 1 and student.call(CHECKOUT, checkout)["loan_id"] == active[0],
                            "无法确认借阅回执")
                    loan_id = active[0]
            if loan_id is not None:
                return_loan(student, loan_id)
        except Exception:
            raise Failure("无法确认本轮归还状态，请在 a1 的借阅页核对 115 号书") from None


def run(port, mock):
    require(1 <= port <= 65535, "端口必须在 1 到 65535 之间")
    label = "模拟演练（不计入真实云验收）" if mock else "真实 FunctionGraph"
    print(f"开始{label}，核对环境与应用预算")
    client = Session(port)
    initial, left = health(client, mock, 15 + 2 + 2)
    print(f"模拟日期 {TODAY}，应用预算已用 {initial} 次，剩余 {left} 次")
    student = Session(port).login("a1", "student")
    buyer = Session(port).login("buyer", "buyer")
    librarian = Session(port).login("librarian", "librarian")
    book = book115(student.call("/api/books?size=50"))
    require(book["title"] == "人工智能概论" and book["total_count"] == book["available_count"] == 1
            and book["version"] == 1 and not any(r["book_id"] == 115 for r in student.call(LOANS)),
            "115 号书已变动，请使用独立的新样例")
    purchase(buyer, 1, 1, 2)
    health(client, mock, 4)
    circulate(student, buyer)
    purchase(buyer, 3, 1, 2)
    health(client, mock, 2)
    for attempt in (1, 2):
        print(f"手动提醒第 {attempt} 次")
        result = librarian.call("/api/admin/reminders/trigger", {})
        require(result["accepted_count"] == 3, "提醒应命中 L02、L09、L10 共 3 条")
        print("accepted_count=3")
    used, left = health(client, mock, 0)
    delta = used - initial
    require(delta == 0 if mock else 4 <= delta <= 19, "应用预算增量异常，请核查是否有并发调用")
    print(f"{label}通过，应用预算增量 {delta} 次，剩余 {left} 次")


class Parser(argparse.ArgumentParser):
    def error(self, message):
        # 不回显可能误作命令行参数传入的凭据或地址。
        self.exit(2, "参数错误，请使用 --port 端口号，模拟演练另加 --allow-mock\n")


if __name__ == "__main__":
    parser = Parser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
                    allow_abbrev=False)
    parser.add_argument("--port", type=int, required=True, help="独立演示应用的本机回环端口")
    parser.add_argument("--allow-mock", action="store_true", help="仅接受模拟应用，拒绝真实云实例")
    args = parser.parse_args()
    try:
        run(args.port, args.allow_mock)
    except Failure as error:
        sys.exit(f"验收未通过，{error}")
    except KeyboardInterrupt:
        sys.exit("验收中断，请核对本轮归还状态")
    except Exception:
        sys.exit("验收未通过，请核对本地接口响应格式和应用日志")
    finally:
        print("仍需核查北京时间 00:10 的真实定时触发、回调成功记录及云端账单。")
        print("accepted_count 仅代表处理数。请核对 reminder 表中 loan_id 2、9、10 各一行，5 无记录。")

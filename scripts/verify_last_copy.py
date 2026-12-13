"""A-W4-1 / LOAN-02 / OPS-02. Run a packaged JAR against disposable PostgreSQL 16."""
import argparse
import hashlib
import json
import math
import os
import re
import secrets
import subprocess
import tempfile
import threading
import time
import uuid
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import datetime
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener

CHECKOUT = "/api/circulation/checkout"
CHECKIN = "/api/circulation/checkin"
LOANS = "/api/circulation/loans"
RESERVE = "/api/circulation/reservations"
DEADLOCKS = "SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()"


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def docker(*args, **kwargs):
    return subprocess.check_output(["docker", *args], timeout=45, text=True, **kwargs).strip()


@contextmanager
def database():
    password = secrets.token_hex(24)
    cid = docker("run", "--rm", "--pull=never", "-d", "-p", "127.0.0.1::5432",
                 "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_USER=week4",
                 "-e", "POSTGRES_PASSWORD", "postgres:16-alpine",
                 env=dict(os.environ, POSTGRES_PASSWORD=password))
    try:
        port = docker("port", cid, "5432/tcp").split(":")[-1]
        for _ in range(45):
            if subprocess.run(["docker", "exec", cid, "pg_isready", "-q", "-h", "127.0.0.1",
                               "-U", "week4"], timeout=10).returncode == 0:
                break
            time.sleep(1)
        else:
            raise TimeoutError("PostgreSQL 启动超时")

        def sql(statement):
            return docker("exec", cid, "psql", "-XqAt", "-U", "week4",
                          "-v", "ON_ERROR_STOP=1", "-c", statement)

        version = sql("SHOW server_version")
        require(version.startswith("16."), version)
        print("PostgreSQL", version, "deadlocks_before=" + sql(DEADLOCKS))
        yield sql, dict(DB_PORT=port, DB_USER="week4", DB_PASSWORD=password, DB_NAME="week4")
    finally:
        docker("stop", "--time", "2", cid)


def request(opener, url, data=None, token=None, allowed=(200,)):
    req = Request(url)
    if data is not None:
        req.data = json.dumps(data).encode()
        req.add_header("Content-Type", "application/json")
        req.add_header("X-CSRF-Token", token)
    try:
        response = opener.open(req, timeout=10)
    except HTTPError as error:
        response = error
    with response:
        require(response.status in allowed, f"{req.selector} HTTP {response.status}")
        return response.status, json.load(response)


@contextmanager
def application(jar, env, seed=False):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    command = [java, "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0"]
    if seed:
        command.append("--seed")
    with tempfile.TemporaryDirectory() as work:
        log = Path(work) / "startup.log"
        with log.open("w") as out:
            process = subprocess.Popen(command, env=env, cwd=work, stdout=out, stderr=out)
        try:
            deadline = time.monotonic() + 60
            while process.poll() is None and time.monotonic() < deadline:
                time.sleep(0.2)
                match = re.search(r"Tomcat started on port (\d+)", log.read_text(errors="replace"))
                if match:
                    base = "http://127.0.0.1:" + match[1]
                    _, health = request(build_opener(ProxyHandler({})), base + "/health")
                    if health["dataset"]["seeded"] and health["cloud"]["mock_mode"]:
                        yield base
                        return
            raise RuntimeError("应用未就绪，请核对 JDK 21、JAR、数据库和样例初始化")
        finally:
            process.terminate()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)


class Session:
    def __init__(self, base, login, password):
        self.base = base
        self.http = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
        self.token = request(self.http, base + "/api/auth/csrf")[1]["csrf_token"]
        _, user = self.call("/api/auth/login", dict(loginName=login, password=password))
        self.token, self.id = user["csrf_token"], user["user_id"]

    def call(self, path, data=None, allowed=(200,)):
        return request(self.http, self.base + path, data, self.token, allowed)


def race(pool, students, path, payloads, times):
    gate = threading.Barrier(len(students), timeout=5)

    def worker(user, body):
        gate.wait()
        start = time.monotonic()
        status, result = user.call(path, body, (200, 409) if path == CHECKOUT else (200,))
        return status, result, (time.monotonic() - start) * 1000

    results = list(pool.map(worker, students, payloads, timeout=20))
    times[path].extend(ms for _, _, ms in results)
    return results


def check_db(sql, count, active):
    # 每轮恰有一笔新增借阅。同一 requestId 重放不能增加记录或版本。
    actual = sql("""
        SELECT available_count, version,
               (SELECT count(*) FROM loan WHERE book_id=115),
               (SELECT count(*) FROM loan WHERE book_id=115 AND returned_on IS NULL),
               (SELECT count(*) FROM request_receipt WHERE operation='checkout'),
               (SELECT count(*) FROM audit_log WHERE action='checkout' AND outcome='success'),
               (SELECT count(*) FROM reservation WHERE book_id=115 AND cancelled_at IS NULL)
        FROM book WHERE book_id=115
    """)
    expected = f"{1-active}|{1+2*count-active}|{count}|{active}|{count}|{count}|3"
    require(actual == expected, f"round={count} DB {actual} expected {expected}")


def exercise(pool, students, sql, i, times):
    bodies = [dict(bookId=115, requestId=str(uuid.uuid4())) for _ in students]
    results = race(pool, students, CHECKOUT, bodies, times)
    winners = [k for k, (status, _, _) in enumerate(results) if status == 200]
    require(len(winners) == 1, f"round={i} 成功数={len(winners)}")
    for k, (status, result, _) in enumerate(results):
        if status == 409:
            require(result["error_code"] == "OUT_OF_STOCK" and result["request_id"] == bodies[k]["requestId"],
                    f"round={i} 失败请求不符合预期")
    k = winners[0]
    loan = results[k][1]
    require(loan["student_id"] == students[k].id and loan["available_count"] == 0
            and loan["version"] == 2*i, f"round={i} 借出回执有误")
    require(students[k].call(CHECKOUT, bodies[k])[1] == loan, "重放结果不一致")
    check_db(sql, i, 1)
    print(f"round={i:02d} HTTP200=1 OUT_OF_STOCK=9 active=1 available=0 version={2*i} "
          f"replay=OK max_ms={max(ms for _, _, ms in results):.2f}")
    return k, bodies[k], loan


def run(jar, sql, db):
    password = secrets.token_hex(16)
    env = dict(db, PATH=os.environ["PATH"], SPRING_PROFILES_ACTIVE="postgres",
               SEED_DEFAULT_PASSWORD=password, HUAWEI_CLOUD_MOCK="true", HUAWEI_OBS_ENABLED="false")
    with application(jar, env, seed=True) as base:
        admin = Session(base, "sysadmin", password)
        major = admin.call("/api/admin/majors")[1][0]["major_id"]
        for i in range(7, 11):
            admin.call("/api/admin/accounts", dict(loginName=f"a{i}", password=password,
                       role="student", majorId=major, displayCode=f"A{i}"), (201,))
        check_db(sql, 0, 0)
        require(sql("SELECT count(*) FROM book") == "15", "初始书目数量有误")
        require(sql("SELECT count(*) FROM loan") == "17", "初始借阅数量有误")
        print("books=15 loans=17 sessions=10")
        # 分别在样例库与容量上限附近运行。扩充的数据均为已归还的合成记录。
        for stage in range(2):
            if stage:
                sql("""
                    INSERT INTO book(title, category, total_count, available_count)
                    SELECT 'W4-' || n, 'W4', 1, 1 FROM generate_series(1,985) AS n;
                    INSERT INTO loan(student_id, book_id, borrowed_on, due_on, returned_on)
                    SELECT (SELECT user_id FROM account WHERE login_name='a' || (1+n%10)),
                           116+n%985, borrowed, borrowed+14, borrowed+7
                    FROM (SELECT n, DATE '2026-01-01' + 8*(n/985) AS borrowed
                          FROM generate_series(0,9962) AS n) history;
                """)
                require(sql("SELECT count(*) FROM book") == "1000", "扩充书目有误")
                require(sql("SELECT count(*) FROM loan") == "9990", "扩充借阅有误")
                print("books=1000 loans=9990 sessions=10")
            students = [Session(base, f"a{i}", password) for i in range(1, 11)]
            times = defaultdict(list)
            with ThreadPoolExecutor(10) as pool:
                for i in range(1 + stage*10, 11 + stage*10):
                    k, body, loan = exercise(pool, students, sql, i, times)
                    race(pool, students, "/api/books", [None]*10, times)
                    race(pool, students, LOANS, [None]*10, times)
                    for active in (True, False):
                        race(pool, students, RESERVE, [dict(bookId=114, active=active, requestId=str(uuid.uuid4()))
                                                     for _ in students], times)
                    if i < 20:
                        checkin(students[k], loan, times)
                        check_db(sql, i, 0)
            if not stage:
                report(times)
        require(sql("SELECT count(*) FROM loan") == "10000", "借阅记录数量有误")
        started = time.monotonic()

    # 最后一笔保持在借，重启不传 --seed 或 --seed-reset。
    with application(jar, env) as base:
        user = Session(base, f"a{k+1}", password)
        book = next(b for b in user.call("/api/books")[1]["items"] if b["book_id"] == 115)
        require(book["available_count"] == 0 and book["version"] == 40, "重启后库存或版本不一致")
        active = [r for r in user.call(LOANS)[1] if r["book_id"] == 115 and not r["returned_on"]]
        require([r["loan_id"] for r in active] == [loan["loan_id"]], "重启后借阅不一致")
        require(user.call(CHECKOUT, body)[1] == loan, "重启后回执有误")
        check_db(sql, 20, 1)
        checkin(user, loan, times)
        check_db(sql, 20, 0)
        elapsed = time.monotonic() - started
        print(f"restart_through_checkin_s={elapsed:.2f} login=OK catalog=OK loan=OK replay=OK "
              "checkin=OK available=1 active=0 version=41 loans=10000")
        require(elapsed <= 3600, "恢复耗时超限")
        report(times)
    require(sql(DEADLOCKS) == "0", "检测到数据库死锁")
    print("deadlocks_after=0 PASS")


def checkin(student, loan, times):
    start = time.monotonic()
    _, returned = student.call(CHECKIN, dict(loanId=loan["loan_id"], requestId=str(uuid.uuid4())))
    times[CHECKIN].append((time.monotonic() - start) * 1000)
    require(returned["available_count"] == 1 and returned["version"] == loan["version"] + 1, "归还有误")


def report(times):
    for path, samples in times.items():
        p95 = sorted(samples)[math.ceil(len(samples) * .95) - 1]
        print(f"{path} n={len(samples)} p95_ms={p95:.2f}")
        require(p95 <= 2000, f"{path} P95 超过 2 秒")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    jar_path = parser.parse_args().jar.resolve(strict=True)
    print("started=" + datetime.now().astimezone().isoformat(timespec="seconds"))
    print("jar_sha256=" + hashlib.sha256(jar_path.read_bytes()).hexdigest())
    with database() as (query, settings):
        run(jar_path, query, settings)

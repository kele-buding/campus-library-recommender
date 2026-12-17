"""B-W4-1: python3 -B verify_backup_restore.py /path/to/campus-library.jar

Requires JDK 21 and postgres:16-alpine already on a local Docker engine.
The source and restored databases live in one disposable container. The
custom-format archive stays in memory. No project files or .env are loaded.
"""
import argparse
import hashlib
import json
import os
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import contextmanager
from datetime import datetime
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener

SOURCE, TARGET = "week4_source", "week4_restored"
ROLE = "week4"
CHECKOUT = "/api/circulation/checkout"
CHECKIN = "/api/circulation/checkin"


class Failure(Exception):
    pass


def require(condition, message):
    if not condition:
        raise Failure(message)


def docker_local():
    # Resolve the context locally and pin the socket even if the user switches contexts.
    host = os.environ.get("DOCKER_HOST")
    if not host or os.environ.get("DOCKER_CONTEXT"):
        host = subprocess.check_output(
            ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"],
            stderr=subprocess.DEVNULL, text=True, timeout=10).strip()
    require(host.startswith(("unix:///", "npipe:////./pipe/")), "需要本机 Docker 套接字")
    env = {k: v for k, v in os.environ.items() if k not in ("DOCKER_HOST", "DOCKER_CONTEXT")}

    def docker(*args, data=None, password=None):
        try:
            return subprocess.check_output(
                ["docker", "--host", host, *args], timeout=60, input=data,
                env=dict(env, POSTGRES_PASSWORD=password) if password else env,
                stderr=subprocess.PIPE)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            step = args[0] if args[0] != "exec" else args[3 if args[1] == "-i" else 2]
            raise Failure(f"Docker {step} 失败，请检查本机引擎和 postgres:16-alpine 镜像") from None

    return docker


@contextmanager
def database():
    docker = docker_local()
    password = secrets.token_hex(24)
    with tempfile.TemporaryDirectory() as tmp:
        cidfile = Path(tmp) / "cid"
        try:
            docker("create", "--pull=never", "--cidfile", str(cidfile),
                   "--name", "library-restore-" + secrets.token_hex(10),
                   "--tmpfs", "/var/lib/postgresql/data", "-p", "127.0.0.1::5432",
                   "-e", "POSTGRES_PASSWORD", "-e", "POSTGRES_USER=" + ROLE,
                   "-e", "POSTGRES_DB=" + SOURCE, "postgres:16-alpine", password=password)
            cid = cidfile.read_text().strip()
            require(re.fullmatch("[0-9a-f]{64}", cid), "容器 ID 无效")
            docker("start", cid)
            port = re.fullmatch(r"127\.0\.0\.1:(\d+)", docker("port", cid, "5432/tcp").decode().strip())
            require(port, "数据库必须只监听本机随机端口")

            def pg(*args, data=None):
                return docker("exec", "-i", cid, *args, data=data)

            def sql(db, query):
                return pg("psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", ROLE, "-d", db,
                          data=query.encode()).decode().strip()

            for _ in range(45):
                try:
                    pg("pg_isready", "-q", "-h", "127.0.0.1", "-U", ROLE, "-d", SOURCE)
                    break
                except Failure:
                    time.sleep(1)
            else:
                raise Failure("PostgreSQL 启动超时")
            version = sql(SOURCE, "SHOW server_version")
            require(version.startswith("16."), "需要 PostgreSQL 16")
            print("PostgreSQL", version, "mock_cloud=true obs=false")
            yield pg, sql, dict(DB_HOST="127.0.0.1", DB_PORT=port[1], DB_USER=ROLE,
                                DB_PASSWORD=password, SEED_DEFAULT_PASSWORD=secrets.token_hex(20))
        finally:
            if cidfile.exists():
                owned = cidfile.read_text().strip()
                if re.fullmatch("[0-9a-f]{64}", owned):
                    docker("rm", "--force", "--volumes", owned)


@contextmanager
def application(jar, db, settings):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else "java"
    env = dict(settings, PATH=os.environ["PATH"], DB_NAME=db, SPRING_PROFILES_ACTIVE="postgres",
               HUAWEI_CLOUD_MOCK="true", HUAWEI_OBS_ENABLED="false")
    command = [java, "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0"]
    if db == SOURCE:
        command.append("--seed")
    with tempfile.TemporaryDirectory() as work:
        log = Path(work) / "startup.log"
        with log.open("wb") as out:
            process = subprocess.Popen(command, cwd=work, env=env, stdout=out, stderr=out)
        try:
            http = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
            deadline = time.monotonic() + 60
            while process.poll() is None and time.monotonic() < deadline:
                time.sleep(0.25)
                match = re.search(r"Tomcat started on port (\d+)", log.read_text(errors="replace"))
                if not match:
                    continue
                base = "http://127.0.0.1:" + match[1]
                try:
                    with http.open(base + "/health", timeout=5) as response:
                        health = json.load(response)
                except URLError:
                    continue
                require(health["cloud"]["mock_mode"] is True, "未启用模拟云")
                if health["database"]["ok"] and health["dataset"]["seeded"]:
                    break
            else:
                raise Failure(f"{db} 应用未就绪，请检查 JDK 21、JAR 和样例数据")

            token = None

            def api(path, body=None):
                req = Request(base + path)
                if body is not None:
                    req.data = json.dumps(body).encode()
                    req.add_header("Content-Type", "application/json")
                    req.add_header("X-CSRF-Token", token)
                try:
                    with http.open(req, timeout=10) as response:
                        return json.load(response)
                except HTTPError as exc:
                    raise Failure(f"{db} {path} HTTP {exc.code}") from None

            token = api("/api/auth/csrf")["csrf_token"]
            user = api("/api/auth/login", dict(loginName="a1", password=env["SEED_DEFAULT_PASSWORD"]))
            token = user["csrf_token"]
            yield api, user["user_id"]
        finally:
            process.terminate()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)


def fingerprint(sql, db):
    # Canonical row order makes this independent of physical heap order after restore.
    tables = sql(db, "SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY 1").splitlines()
    require(tables and all(re.fullmatch("[a-z_0-9]+", t) for t in tables), "异常的库表清单")
    hashes = sql(db, " UNION ALL ".join(
        f"""SELECT '{t}', count(*), encode(sha256(convert_to(
               coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r))::text, '[]'),
               'UTF8')), 'hex') FROM public."{t}" AS r""" for t in tables) + " ORDER BY 1")
    sequences = sql(db, "SELECT sequencename,last_value FROM pg_sequences "
                        "WHERE schemaname='public' ORDER BY 1")
    require(sequences, "缺失自增序列")
    return hashes, sequences


def check_state(sql, db, stage, borrowed, returned=0):
    active = borrowed - returned
    result = sql(db, """
        SELECT (SELECT count(*) FROM book), (SELECT count(*) FROM loan),
               (SELECT count(*) FROM loan WHERE returned_on IS NULL),
               (SELECT count(*) FROM loan WHERE book_id=115 AND returned_on IS NULL),
               available_count, version,
               (SELECT count(*) FROM reservation WHERE book_id=115 AND cancelled_at IS NULL),
               (SELECT count(*) FROM request_receipt WHERE operation='checkout'),
               (SELECT count(*) FROM request_receipt WHERE operation='checkin'),
               (SELECT count(*) FROM audit_log WHERE action='checkout' AND outcome='success'),
               (SELECT count(*) FROM audit_log WHERE action='checkin' AND outcome='success')
        FROM book WHERE book_id=115
    """)
    expected = [15, 17+borrowed, 4+active, active, 1-active, 1+borrowed+returned,
                3, borrowed, returned, borrowed, returned]
    require(result == "|".join(map(str, expected)), f"{stage} 库存、借阅、预约、回执或审计不符")
    print(f"{stage} books=15 loans={17+borrowed} book=115 active={active} available={1-active} "
          f"version={1+borrowed+returned} reservations=3 checkout_receipts={borrowed} "
          f"checkin_receipts={returned} audit=OK")


def verify(jar, pg, sql, settings):
    body = dict(bookId=115, requestId=str(uuid.uuid4()))
    with application(jar, SOURCE, settings) as (api, actor):
        check_state(sql, SOURCE, "seed", 0)
        loan = api(CHECKOUT, body)
        require(loan["student_id"] == actor and loan["book_id"] == 115
                and loan["available_count"] == 0 and loan["version"] == 2, "借出回执不符")

    # Stop all application writers so the source fingerprint describes the dump exactly.
    check_state(sql, SOURCE, "before_dump", 1)
    original = fingerprint(sql, SOURCE)
    started = time.monotonic()
    archive = pg("pg_dump", "-Fc", "-U", ROLE, "-d", SOURCE)
    require(archive.startswith(b"PGDMP"), "未生成 PostgreSQL 自定义格式备份")
    print(f"pg_dump=OK bytes={len(archive)} archive_sha256={hashlib.sha256(archive).hexdigest()}")
    pg("createdb", "-U", ROLE, "-T", "template0", TARGET)
    require(sql(TARGET, "SELECT count(*) FROM pg_tables WHERE schemaname='public'") == "0",
            "还原库非空")
    pg("pg_restore", "--exit-on-error", "--single-transaction", "-U", ROLE, "-d", TARGET, data=archive)
    require(fingerprint(sql, TARGET) == original, "恢复后的表数据或自增序列不一致")
    print(f"pg_restore=OK tables={len(original[0].splitlines())} rows_sha256_match=true "
          f"sequences_match=true dump_restore_s={time.monotonic()-started:.2f}")
    check_state(sql, TARGET, "restored", 1)
    with application(jar, TARGET, settings) as (api, restored_actor):
        require(actor == restored_actor, "还原后登录身份不一致")
        books = [b for b in api("/api/books")["items"] if b["book_id"] == 115]
        require(len(books) == 1 and books[0]["available_count"] == 0 and books[0]["version"] == 2,
                "还原后馆藏查询不符")
        active = [r["loan_id"] for r in api("/api/circulation/loans")
                  if r["book_id"] == 115 and not r["returned_on"]]
        require(active == [loan["loan_id"]], "还原后在借记录不符")
        require(api(CHECKOUT, body) == loan, "还原后的回执重放不一致")
        check_state(sql, TARGET, "replay", 1)
        returned = api(CHECKIN, dict(loanId=loan["loan_id"], requestId=str(uuid.uuid4())))
        require(returned["loan_id"] == loan["loan_id"] and returned["available_count"] == 1
                and returned["version"] == 3 and returned["returned_on"], "归还回执不符")
    check_state(sql, TARGET, "checkin", 1, 1)
    require(fingerprint(sql, SOURCE) == original, "源库发生了意外变更")
    print(f"source_unchanged=true login=OK catalog=OK replay=OK checkin=OK "
          f"dump_through_checkin_s={time.monotonic()-started:.2f}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    jar_path = parser.parse_args().jar.resolve()
    if not jar_path.is_file():
        parser.error("请指定存在的可执行 JAR")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    try:
        print("started=" + datetime.now().astimezone().isoformat(timespec="seconds"))
        print("jar_sha256=" + hashlib.sha256(jar_path.read_bytes()).hexdigest())
        with database() as resources:
            verify(jar_path, *resources)
        print("cleanup=OK PASS")
    except Failure as error:
        sys.exit(f"FAIL {error}")
    except KeyboardInterrupt:
        sys.exit("FAIL 验收已中断")
    except Exception as error:
        sys.exit(f"FAIL {type(error).__name__}，请检查本机 Docker、JDK 21 及应用接口")

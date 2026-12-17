"""Run INIT-01 or the Maven suite against a disposable local PostgreSQL 16 database."""
import argparse
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys

from verify_backup_restore import database, Failure, SOURCE, require


def verify(options):
    mvn = shutil.which("mvn")
    require(mvn, "未找到 Maven，请核对 PATH 和 JDK 21")
    # Do not inherit Spring profiles, cloud keys or database overrides from the shell.
    keep = ("PATH", "JAVA_HOME", "HOME", "TMPDIR", "LANG", "LC_ALL", "USERPROFILE",
            "SystemRoot", "COMSPEC", "TEMP", "TMP", "PATHEXT")
    env = {key: os.environ[key] for key in keep if key in os.environ}
    args = [mvn, "-B"]
    if options.offline:
        args.append("-o")
    if options.maven_repo:
        args.append("-Dmaven.repo.local=" + str(options.maven_repo.resolve()))
    if options.init_only:
        args.append("-Dtest=SeedDatasetServiceTest#init01_seedIsIdempotentAndMatchesChapter13")
    with database() as (_, sql, db):
        args.extend([f"-Dspring.datasource.url=jdbc:postgresql://127.0.0.1:{db['DB_PORT']}/{SOURCE}",
                     "-Dspring.datasource.username=" + db["DB_USER"],
                     "-Dspring.datasource.driver-class-name=org.postgresql.Driver",
                     "-Dspring.flyway.locations=classpath:db/migration/postgres",
                     "test" if options.init_only else "package"])
        env["SPRING_DATASOURCE_PASSWORD"] = db["DB_PASSWORD"]
        result = subprocess.run(args, env=env, cwd=Path(__file__).resolve().parents[1])
        require(result.returncode == 0, "Maven 测试未通过")
        require(sql(SOURCE, "SELECT count(*) FROM flyway_schema_history WHERE success") != "0",
                "临时数据库未应用迁移")
        require(sql(SOURCE, "SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()") == "0",
                "临时数据库出现死锁")
        if options.init_only:
            # INIT-01 inserts an extra book after checking the seed to verify the new ID.
            row = sql(SOURCE, """SELECT (SELECT count(*) FROM book WHERE book_id BETWEEN 101 AND 115),
                       (SELECT count(*) FROM major),
                       available_count, (SELECT count(*) FROM reservation WHERE book_id=115
                       AND cancelled_at IS NULL) FROM book WHERE book_id=115""")
            require(row == "15|2|1|3", "初始化样例不符")
            print("INIT-01 books=15 majors=2 book=115 available=1 reservations=3")
    print("deadlocks=0 cleanup=OK PASS")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--init-only", action="store_true", help="只运行 INIT-01")
    parser.add_argument("--offline", action="store_true", help="使用 Maven 离线缓存")
    parser.add_argument("--maven-repo", type=Path, help="指定 Maven 本地仓库目录")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    try:
        verify(parser.parse_args())
    except (Failure, OSError, subprocess.SubprocessError) as error:
        sys.exit(f"FAIL {error}")
    except KeyboardInterrupt:
        sys.exit("FAIL 验收已中断")

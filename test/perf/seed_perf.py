# -*- coding: utf-8 -*-
"""LibMS 压测造数脚本（test/perf/seed_perf.py）——只写专用库 library_db_perf。

用途：为 docs/22_性能口径与压测指南.md 的 M/L 数据档批量造数，
      供 test/perf/run_perf.py 压测与巡检耗时实测使用。

用法：
  set LIBMS_DB_PWD=***                # 必填：MySQL root 口令（脚本不提供默认值）
  python test/perf/seed_perf.py --profile M --dry-run    # 只看计划，不写库
  python test/perf/seed_perf.py --profile M              # 实跑（先 DROP/CREATE library_db_perf）
  python test/perf/seed_perf.py --profile L

环境变量：
  LIBMS_DB_PWD  必填，MySQL root 口令
  LIBMS_MYSQL   可选，mysql 客户端路径；缺省从 PATH 查找

安全护栏：
  目标库必须以 `_perf` 结尾（默认 library_db_perf）；显式拒绝 library_db / library_db_test。
  本脚本只操作 --db 指定的 perf 专用库，不会连接或修改其他库。

数据档（docs/22 §2）：
  M：5,000 图书 / 2,000 读者 / 50,000 借阅记录 / 200,000 operation_log
  L：20,000 图书 / 5,000 读者 / 100,000 借阅记录 / 500,000 operation_log
  S（演示种子）无需造数：直接用 docs/04_数据库设计.sql 的种子即可。
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import perf_common as PC

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

DEFAULT_DB = "library_db_perf"
PROFILES = {
    "M": {"books": 5000, "readers": 2000, "borrows": 50000, "logs": 200000},
    "L": {"books": 20000, "readers": 5000, "borrows": 100000, "logs": 500000},
}
# docs/04_数据库设计.sql 种子基线行数（用于计算需新增行数）
SEED_BASE = {"books": 6, "readers": 4, "borrows": 8, "logs": 3}
# 与 docs/04 种子一致的 BCrypt 密文（明文 123456），生成的读者账号可直接用于 run_perf 登录
SEED_PASSWORD_HASH = "$2a$10$.BJ/jhuBGR0rVl.cUj0.HeqKCuzjeEe.iRdB6CAikH3A1fbkUS.iC"
# 数字序列派生表：10 行数字交叉连接（避免递归 CTE 深度限制；bench_api.py 的 fill_scale 同思路）
_DIGIT = ("(SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 "
          "UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)")

COUNT_SQL = """
SELECT 'sys_user' AS t, COUNT(*) AS c FROM sys_user
UNION ALL SELECT 'category', COUNT(*) FROM category
UNION ALL SELECT 'publisher', COUNT(*) FROM publisher
UNION ALL SELECT 'book', COUNT(*) FROM book
UNION ALL SELECT 'borrow_record', COUNT(*) FROM borrow_record
UNION ALL SELECT 'fine_record', COUNT(*) FROM fine_record
UNION ALL SELECT 'notice', COUNT(*) FROM notice
UNION ALL SELECT 'operation_log', COUNT(*) FROM operation_log
UNION ALL SELECT 'reservation', COUNT(*) FROM reservation
UNION ALL SELECT 'notification', COUNT(*) FROM notification;
"""
READERS_COUNT_SQL = "SELECT COUNT(*) FROM sys_user WHERE role='READER';"


def validate_db_name(db):
    """返回 None 表示通过；否则返回中文拒绝原因。"""
    if not db or not re.match(r"^[A-Za-z0-9_]+$", db):
        return "库名 %r 非法（只允许字母/数字/下划线）" % db
    if db in ("library_db", "library_db_test"):
        return "禁止操作 %r（演示库/回归库）" % db
    if not db.endswith("_perf"):
        return "库名 %r 必须以 _perf 结尾（只允许写入性能专用库，如 %s）" % (db, DEFAULT_DB)
    return None


def find_mysql():
    return os.environ.get("LIBMS_MYSQL") or shutil.which("mysql")


def mysql_cmd(mysql, pwd, db=None):
    cmd = [mysql, "-uroot", "-p" + pwd, "--default-character-set=utf8mb4", "-N", "-B"]
    if db:
        cmd.append(db)
    return cmd


def _clean_stderr(stderr):
    """去掉 mysql 命令行口令警告，只保留真正的错误信息。"""
    lines = [ln for ln in (stderr or "").splitlines()
             if "Using a password on the command line interface can be insecure" not in ln]
    return "\n".join(lines).strip()


def run_sql(mysql, pwd, sql, db=None, timeout=1800):
    """执行 SQL，返回 (returncode, stdout, stderr)。"""
    try:
        r = subprocess.run(mysql_cmd(mysql, pwd, db), input=sql, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired:
        return 124, "", "执行超时（>%ss）" % timeout
    except Exception as e:
        return 1, "", "%s: %s" % (type(e).__name__, e)
    return r.returncode, (r.stdout or "").strip(), _clean_stderr(r.stderr)


def load_schema_sql(root):
    """读取 docs/04 建表脚本并去掉 CREATE DATABASE / USE 行（由脚本自行建库并指定 db）。"""
    path = os.path.join(root, "docs", "04_数据库设计.sql")
    with open(path, encoding="utf-8") as f:
        raw = f.read()
    kept = []
    for line in raw.splitlines():
        up = line.strip().upper()
        if up.startswith("CREATE DATABASE") or up.startswith("USE "):
            continue
        kept.append(line)
    return "\n".join(kept) + "\n"


def seq_subquery(limit):
    """生成 1..limit 的整数序列派生表（纯 SQL 数字交叉连接，避免递归 CTE 深度限制）。"""
    places = len(str(limit))
    parts = []
    terms = []
    for i in range(places):
        alias = "d%d" % i
        parts.append("%s %s" % (_DIGIT, alias))
        terms.append("%s.n * %d" % (alias, 10 ** i))
    return "(SELECT %s + 1 AS n FROM %s) s WHERE s.n <= %d" % (
        " + ".join(terms), " CROSS JOIN ".join(parts), limit)


def build_statements(profile):
    """返回 [(说明, SQL), ...]：批量插入 + 自洽校准。"""
    books, readers = profile["books"], profile["readers"]
    borrows, logs = profile["borrows"], profile["logs"]
    extra_books = books - SEED_BASE["books"]
    extra_readers = readers - SEED_BASE["readers"]
    extra_borrows = borrows - SEED_BASE["borrows"]
    extra_logs = logs - SEED_BASE["logs"]
    if min(extra_books, extra_readers, extra_borrows, extra_logs) <= 0:
        raise ValueError("数据档目标小于 docs/04 种子基线，无法造数")

    stmts = []
    # 1) 读者：perf_reader_0001..，密码同种子（明文 123456），证号 PR00000001..
    stmts.append(("插入读者（sys_user, role=READER）", f"""
INSERT INTO sys_user (username, password, real_name, role, reader_no, gender, phone, status,
                      borrowed_count, borrow_limit, max_unpaid, email_notify)
SELECT CONCAT('perf_reader_', LPAD(s.n, 4, '0')), '{SEED_PASSWORD_HASH}',
       CONCAT('性能读者', LPAD(s.n, 4, '0')), 'READER',
       CONCAT('PR', LPAD(s.n, 8, '0')), (s.n % 2) + 1,
       CONCAT('139', LPAD(s.n, 8, '0')), 1, 0, 5, 0.00, 1
FROM {seq_subquery(extra_readers)};
"""))
    # 2) 图书：isbn=9787+9 位序号（与种子 isbn 不冲突），书名含“性能测试”供中缀检索压测
    stmts.append(("插入图书（book）", f"""
INSERT INTO book (isbn, title, author, category_id, publisher_id, publish_date, price,
                  total_stock, stock, borrow_count, location, description, deleted)
SELECT CONCAT('9787', LPAD(s.n, 9, '0')),
       CONCAT('性能测试图书', LPAD(s.n, 5, '0')),
       CONCAT('作者', LPAD(s.n, 5, '0')),
       (s.n % 4) + 1, (s.n % 4) + 1,
       DATE_ADD('2015-01-01', INTERVAL (s.n % 3600) DAY),
       ROUND(20 + (s.n % 80), 2),
       30, 30, 0,
       CONCAT('P-', (s.n % 400)),
       '性能测试数据', 0
FROM {seq_subquery(extra_books)};
"""))
    # 3) 借阅记录：只引用生成图书（id 7..books）与全部读者（id 3..readers+2）；
    #    约 20% 在借（status=1，return_date NULL），其余已还（status=2，未逾期）；
    #    乘数 7919 与图书数互质，使借阅均匀分布且单书在借数远小于 total_stock=30
    gen_books = extra_books
    stmts.append(("插入借阅记录（borrow_record）", f"""
INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, return_date, status, renew_count)
SELECT 3 + (s.n % {readers}),
       7 + ((s.n * 7919) % {gen_books}),
       DATE_SUB(CURDATE(), INTERVAL (s.n % 720) DAY),
       DATE_ADD(DATE_SUB(CURDATE(), INTERVAL (s.n % 720) DAY), INTERVAL 30 DAY),
       CASE WHEN s.n % 10 < 2 THEN NULL
            ELSE DATE_ADD(DATE_SUB(CURDATE(), INTERVAL (s.n % 720) DAY), INTERVAL 5 + (s.n % 24) DAY) END,
       CASE WHEN s.n % 10 < 2 THEN 1 ELSE 2 END,
       s.n % 2
FROM {seq_subquery(extra_borrows)};
"""))
    # 4) 操作日志：分布在最近 365 天，user_id 取 1..6（种子账号，必然存在）
    stmts.append(("插入操作日志（operation_log）", f"""
INSERT INTO operation_log (user_id, operation, detail, ip, create_time)
SELECT 1 + (s.n % 6),
       ELT(1 + (s.n % 6), 'LOGIN', 'BORROW', 'RETURN', 'RENEW', 'UPDATE_BOOK', 'UPDATE_USER'),
       CONCAT('性能测试操作日志 #', s.n),
       CONCAT('192.168.', s.n % 255, '.', (s.n * 7) % 255),
       DATE_SUB(NOW(), INTERVAL (s.n % 31536000) SECOND)
FROM {seq_subquery(extra_logs)};
"""))
    # 5) 自洽校准：保持巡检 R1（库存自洽）/ R2（在借数一致）无异常
    stmts.append(("校准库存（book.stock = total_stock - 在借/已赔偿）", """
UPDATE book b
LEFT JOIN (SELECT book_id, COUNT(*) c FROM borrow_record WHERE status IN (1, 3) GROUP BY book_id) t
  ON t.book_id = b.id
SET b.stock = b.total_stock - COALESCE(t.c, 0);
"""))
    stmts.append(("校准读者在借数（sys_user.borrowed_count）", """
UPDATE sys_user u
LEFT JOIN (SELECT user_id, COUNT(*) c FROM borrow_record WHERE status = 1 GROUP BY user_id) t
  ON t.user_id = u.id
SET u.borrowed_count = COALESCE(t.c, 0)
WHERE u.role = 'READER';
"""))
    stmts.append(("累加图书借阅次数（book.borrow_count）", """
UPDATE book b
LEFT JOIN (SELECT book_id, COUNT(*) c FROM borrow_record GROUP BY book_id) t
  ON t.book_id = b.id
SET b.borrow_count = b.borrow_count + COALESCE(t.c, 0);
"""))
    return stmts


def print_plan(db, profile_name, profile, mysql, pwd_set):
    print("=" * 72)
    print("[dry-run] seed_perf 造数计划（不执行任何写库操作）")
    print("=" * 72)
    print("目标库      : %s（护栏通过：以 _perf 结尾，不触碰 library_db / library_db_test）" % db)
    print("档位        : %s" % profile_name)
    print("规模目标    : book=%s / 读者(READER)=%s / borrow_record=%s / operation_log=%s" % (
        format(profile["books"], ","), format(profile["readers"], ","),
        format(profile["borrows"], ","), format(profile["logs"], ",")))
    print("种子基线    : book=%d / READER=%d / borrow_record=%d / operation_log=%d（docs/04 种子）" % (
        SEED_BASE["books"], SEED_BASE["readers"], SEED_BASE["borrows"], SEED_BASE["logs"]))
    print("需新增行数  : book=%s / READER=%s / borrow_record=%s / operation_log=%s" % (
        format(profile["books"] - SEED_BASE["books"], ","),
        format(profile["readers"] - SEED_BASE["readers"], ","),
        format(profile["borrows"] - SEED_BASE["borrows"], ","),
        format(profile["logs"] - SEED_BASE["logs"], ",")))
    print("mysql 客户端: %s" % (mysql or "未找到（实跑前请把 mysql 加入 PATH 或设置 LIBMS_MYSQL）"))
    print("LIBMS_DB_PWD: %s" % ("已设置" if pwd_set else "未设置（实跑必须设置，脚本不提供默认值）"))
    stmts = build_statements(profile)
    print("步骤：")
    print("  1. DROP DATABASE IF EXISTS `%s`; CREATE DATABASE `%s` ...（仅此专用库）" % (db, db))
    print("  2. 执行 docs/04_数据库设计.sql 的建表/索引/CHECK/种子（去掉 CREATE DATABASE 与 USE 行）")
    for i, (desc, _sql) in enumerate(stmts, 3):
        print("  %d. %s" % (i, desc))
    print("  %d. 查询并打印 10 张表实际行数，校验 M/L 目标" % (len(stmts) + 3))
    print("说明：S 演示档无需造数，直接使用 docs/04 种子即可。")
    print("=" * 72)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="LibMS 压测造数脚本：只写专用库 library_db_perf（强制 _perf 护栏）。",
        epilog="环境变量：LIBMS_DB_PWD 必填（MySQL root 口令）；LIBMS_MYSQL 可选（mysql 客户端路径）。"
               "示例：python test/perf/seed_perf.py --profile M --dry-run；实跑前先确保目标库无其他用途。")
    parser.add_argument("--profile", type=str.upper, choices=["M", "L"], default="M",
                        help="数据档：M=5000 书/2000 读者/50000 借阅/200000 日志（默认）；"
                             "L=20000/5000/100000/500000")
    parser.add_argument("--db", default=DEFAULT_DB,
                        help="目标库名（默认 %s；必须以 _perf 结尾，拒绝 library_db / library_db_test）" % DEFAULT_DB)
    parser.add_argument("--dry-run", action="store_true", help="只打印计划与预计行数，不执行任何写库操作")
    args = parser.parse_args(argv)

    err = validate_db_name(args.db)
    if err:
        print("[护栏] 拒绝：%s" % err)
        return 2
    profile = PROFILES[args.profile]
    mysql = find_mysql()
    pwd = os.environ.get("LIBMS_DB_PWD") or ""

    if args.dry_run:
        print_plan(args.db, args.profile, profile, mysql, bool(pwd))
        return 0
    if not pwd:
        print("[ERROR] 未设置环境变量 LIBMS_DB_PWD（MySQL root 口令，脚本不提供默认值）。")
        return 2
    if not mysql:
        print("[ERROR] 未找到 mysql 客户端：请把 mysql 加入 PATH 或设置 LIBMS_MYSQL。")
        return 2

    db = args.db
    err = validate_db_name(db)  # DROP 前最后一道护栏
    if err:
        print("[护栏] 拒绝：%s" % err)
        return 2
    root = PC.find_project_root()

    print("=" * 72)
    print("LibMS 压测造数：档位 %s → 库 %s" % (args.profile, db))
    print("=" * 72)
    t_all = time.perf_counter()

    rc, out, err_s = run_sql(
        mysql, pwd,
        "DROP DATABASE IF EXISTS `%s`;\n"
        "CREATE DATABASE `%s` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;" % (db, db),
        timeout=300)
    if rc != 0:
        print("[FAIL] 重建库失败（rc=%s）：%s" % (rc, err_s[:500] or out[:500]))
        return 1
    print("[1/4] 已重建专用库 %s（DROP + CREATE）" % db)

    schema_sql = load_schema_sql(root)
    rc, out, err_s = run_sql(mysql, pwd, schema_sql, db=db, timeout=600)
    if rc != 0:
        print("[FAIL] 导入 docs/04 建表/种子失败（rc=%s）：%s" % (rc, err_s[:800] or out[:800]))
        return 1
    print("[2/4] 已导入 docs/04 建表/索引/CHECK/种子")

    stmts = build_statements(profile)
    for i, (desc, sql) in enumerate(stmts, 1):
        t0 = time.perf_counter()
        rc, out, err_s = run_sql(mysql, pwd, sql, db=db, timeout=3600)
        dt = time.perf_counter() - t0
        if rc != 0:
            print("[FAIL] %s 失败（rc=%s，%.1fs）：%s" % (desc, rc, dt, err_s[:800] or out[:800]))
            return 1
        print("  [3/4.%d] %s … %.2fs" % (i, desc, dt))

    rc, out, err_s = run_sql(mysql, pwd, COUNT_SQL, db=db, timeout=300)
    if rc != 0:
        print("[FAIL] 行数核对查询失败（rc=%s）：%s" % (rc, err_s[:500]))
        return 1
    counts = {}
    for line in out.splitlines():
        parts = line.split("\t")
        if len(parts) == 2 and parts[1].strip().isdigit():
            counts[parts[0].strip()] = int(parts[1].strip())
    rc2, out2, _err2 = run_sql(mysql, pwd, READERS_COUNT_SQL, db=db, timeout=120)
    reader_count = int(out2.strip()) if rc2 == 0 and out2.strip().isdigit() else -1

    print("[4/4] 各表实际行数：")
    for t in ("sys_user", "category", "publisher", "book", "borrow_record", "fine_record",
              "notice", "operation_log", "reservation", "notification"):
        print("  %-16s %s" % (t, counts.get(t, "?")))
    print("  %-16s %s" % ("READER(读者)", reader_count))

    expected = {
        "book": profile["books"],
        "borrow_record": profile["borrows"],
        "operation_log": profile["logs"],
        "READER": profile["readers"],
    }
    actual = {
        "book": counts.get("book"),
        "borrow_record": counts.get("borrow_record"),
        "operation_log": counts.get("operation_log"),
        "READER": reader_count,
    }
    bad = [k for k in expected if actual.get(k) != expected[k]]
    if bad:
        print("[FAIL] 行数与目标不符：%s" % ", ".join(
            "%s 期望 %s 实际 %s" % (k, expected[k], actual.get(k)) for k in bad))
        return 1
    print("完成：库 %s 造数达标（耗时 %.1fs）。" % (db, time.perf_counter() - t_all))
    return 0


if __name__ == "__main__":
    sys.exit(main())

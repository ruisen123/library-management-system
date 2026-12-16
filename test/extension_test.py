# -*- coding: utf-8 -*-
"""LibMS 扩展功能回归（批次 A）：读者自助注册 + 续借欠费联动

覆盖：
  [1] 自助注册：注册即登录、角色固定 READER、证号系统分配、密码 BCrypt、审计留痕
  [2] 注册边界：重复登录名 / 重复手机号 / 弱密码 / 非法手机号 / 非法登录名 / role 提权注入
  [3] 续借联动：有未缴罚金禁续借，缴清后可续借
  [4] 注册限流：同一 IP 窗口内超过阈值被拒

自包含运行（2026-12-16 起）：
  本套件共 8 次 /auth/register 调用，而后端注册限流计数在进程内存（5 次/60 分钟）。
  之前跑在共享后端上会占满全站额度，必须排在全量套件最后、重跑前重启后端。
  现在本套件自己起一个随机端口的临时后端 + 临时库 library_db_exttest（种子来自 docs/04），
  结束后杀进程并删临时库——共享后端 8080 与主库 library_db 完全不受影响，
  因此可任意顺序、任意次数重复运行，不再污染其它套件。

用法（运行器会自动重置种子；脚本自己起/停临时后端与临时库）：
    python test/extension_test.py
前置：本机 MySQL 可用（root / LIBMS_DB_PWD 默认 123456；CI 用 LIBMS_DB_HOST/PORT），
      backend/target/libms-backend-1.0.0.jar 已构建。
"""
import json
import os
import re
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAR = os.path.join(ROOT, "backend", "target", "libms-backend-1.0.0.jar")
SEED = os.path.join(ROOT, "docs", "04_数据库设计.sql")
DB_TMP = "library_db_exttest"

BASE = "http://localhost:8080"
API_PORT = 0
PASS = 0
FAIL = 0
DB_PWD = os.environ.get("LIBMS_DB_PWD", "123456")
DB_HOST = os.environ.get("LIBMS_DB_HOST", "").strip()
DB_PORT = os.environ.get("LIBMS_DB_PORT", "").strip()
MYSQL_CANDIDATES = ("mysql", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")


def mysql_exe():
    for c in MYSQL_CANDIDATES:
        if os.path.isabs(c):
            if os.path.isfile(c):
                return c
        else:
            return c
    return None


def mysql_args(exe):
    """与 _common.mysql_args 同口径：默认走本机，CI 通过环境变量指定 TCP 地址。"""
    args = [exe, "-uroot", "-p" + DB_PWD]
    if DB_HOST:
        args += ["-h", DB_HOST]
    if DB_PORT:
        args += ["-P", DB_PORT]
    return args


def db_one(sql, database=DB_TMP):
    """标量查询：对「mysql 返回码 0 但 stdout 为空」的瞬态读空重试 2 次（2026-12-16 加固）。

    仅对 SELECT 重试；INSERT/UPDATE/DELETE 等写语句直接返回一次执行结果（避免重复写入）。
    """
    import time as _time
    got = _db_one_raw(sql, database)
    if sql.lstrip()[:6].upper() != "SELECT":
        return got
    for _ in range(2):
        if got != "":
            break
        _time.sleep(0.25)
        got = _db_one_raw(sql, database)
    return got


def _db_one_raw(sql, database=DB_TMP):
    exe = mysql_exe()
    if exe is None:
        return None
    try:
        r = subprocess.run(mysql_args(exe) + ["-N", "-e", f"USE {database}; " + sql],
                           capture_output=True, text=True, encoding="utf-8",
                           errors="replace", timeout=20)
        if r.returncode == 0:
            return r.stdout.strip()
    except Exception:
        pass
    return None


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("token", token)
    try:
        resp = urllib.request.urlopen(r, timeout=15)
        return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode("utf-8"))
        except Exception:
            return e.code, {}
    except Exception as e:
        return -1, {"code": -1, "msg": "EXC:" + str(e)}


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"  [PASS] {name}")
    else:
        FAIL += 1
        print(f"  [FAIL] {name}  {detail}")


def login(u, p="123456"):
    return req("POST", "/auth/login", body={"username": u, "password": p})[1]


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def wait_backend(timeout=90):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            urllib.request.urlopen(f"http://localhost:{API_PORT}/auth/login", timeout=2)
            return True
        except urllib.error.HTTPError:
            return True
        except Exception:
            time.sleep(1)
    return False


def prepare_temp_db():
    """用 docs/04 建临时库（库名替换），返回 (ok, 说明)。不触碰 library_db。"""
    exe = mysql_exe()
    if exe is None:
        return False, "未找到 mysql 客户端"
    if not os.path.isfile(SEED):
        return False, f"种子文件不存在：{SEED}"
    try:
        prep = subprocess.run(mysql_args(exe) + ["--default-character-set=utf8mb4", "-e",
                               f"DROP DATABASE IF EXISTS {DB_TMP}; CREATE DATABASE {DB_TMP} "
                               f"DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"],
                              capture_output=True, timeout=60)
        if prep.returncode != 0:
            return False, "重建临时库失败：" + (prep.stderr or b"").decode("utf-8", "replace")[:200]
        with open(SEED, encoding="utf-8") as f:
            sql = f.read().replace("library_db", DB_TMP)
        r = subprocess.run(mysql_args(exe) + ["--default-character-set=utf8mb4", DB_TMP],
                           input=sql.encode("utf-8"), capture_output=True, timeout=120)
        if r.returncode != 0:
            return False, "临时库种子导入失败：" + (r.stderr or b"").decode("utf-8", "replace")[:200]
        tbls = db_one("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE();")
        if tbls != "10":
            return False, f"临时库表数异常（期望 10，实际 {tbls}）"
        return True, f"临时库 {DB_TMP} 就绪（10 表；library_db 不受影响）"
    except Exception as e:
        return False, f"临时库准备异常：{e}"


def stop_backend(proc):
    if proc is None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/PID", str(proc.pid), "/F", "/T"], capture_output=True)
    else:
        proc.terminate()
        try:
            proc.wait(timeout=15)
        except Exception:
            proc.kill()
    try:
        proc.wait(timeout=20)
    except Exception:
        pass


def main():
    global BASE, API_PORT
    print("=" * 72)
    print("LibMS 扩展功能回归（批次 A：自助注册 / 续借欠费联动）—— 自包含临时后端")
    print("=" * 72)
    if not os.path.isfile(JAR):
        print("  [FAIL] 未找到 backend jar，请先 mvn -B -DskipTests package")
        return 2

    API_PORT = free_port()
    BASE = f"http://localhost:{API_PORT}"
    ok, msg = prepare_temp_db()
    print("  [OK] " + msg if ok else "  [FAIL] " + msg)
    if not ok:
        return 1

    env = dict(os.environ)
    env.update({
        "DB_NAME": DB_TMP, "DB_USERNAME": "root", "DB_PASSWORD": DB_PWD,
        "JWT_SECRET": "libms-local-dev-secret-key-please-change-32bytes",
        "APP_API_DOCS_ENABLED": "false", "MAIL_ENABLED": "false",
        "APP_NOTIFY_REMINDER_CRON": "0 0 0 1 1 ?",
        "APP_RESERVATION_EXPIRE_DELAY_MS": "3600000",
        "APP_RESERVATION_EXPIRE_SCAN_MS": "3600000",
        "APP_NOTIFICATION_EMAIL_SCAN_MS": "3600000",
    })
    if DB_HOST:
        env["DB_HOST"] = DB_HOST
    if DB_PORT:
        env["DB_PORT"] = DB_PORT
    proc = subprocess.Popen(["java", "-jar", JAR, f"--server.port={API_PORT}"],
                            cwd=ROOT, env=env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        if not wait_backend():
            print(f"  [FAIL] 临时后端 :{API_PORT} 未就绪")
            return 1

        # 本套件不直接改种子数据；先确认种子基线（重复执行时提示而不是静默漂移）
        expect = {"sys_user": 6, "category": 4, "publisher": 4, "book": 6,
                  "borrow_record": 8, "fine_record": 3, "notice": 3, "operation_log": 3}
        bad = []
        for table, want in expect.items():
            got = db_one(f"SELECT COUNT(*) FROM {table};")
            if got is None:
                print("  [SKIP] mysql 不可用，跳过种子基线校验")
                break
            if got != str(want):
                bad.append(f"{table}={got}(期望{want})")
        if bad:
            print(f"  [BASELINE FAIL] 种子基线不符：{' '.join(bad)}")
            print("  请先重置种子（mysql < docs/04_数据库设计.sql）后重跑本脚本")
            return 1
        else:
            print("  [OK] 种子基线校验通过：6/4/4/6/8/3/3/3")

        at = login("admin")["data"]["token"]
        lt = login("librarian01")["data"]["token"]
        rt = login("reader001")["data"]["token"]

        suffix = str(int(time.time()))[-6:]
        reg_user = "reg" + suffix
        reg_phone = "139" + suffix + "01"
        created_users = []

        # ============ [0] 注册限流额度前置探测 ============
        # 限流计数在临时后端进程内存里，新进程额度必然充足；
        # 仍保留探测：若未来有人把本脚本改回共享后端，会明确报 [ENV-BLOCKED] 而不是 10 条派生假红。
        print("\n[0] 注册限流额度前置探测")
        _probe_user = "probe" + suffix
        _c, _pb = req("POST", "/auth/register", body={
            "username": _probe_user, "password": "abc12345", "realName": "额度探测",
            "phone": "138" + suffix + "99", "gender": 1
        })
        _probe_msg = str(_pb.get("msg", ""))
        if _pb.get("code") != 200 and "频繁" in _probe_msg:
            print("  [ENV-BLOCKED] 注册限流额度已耗尽（%s）" % _probe_msg[:50])
            print("  本套件无法在当前后端进程上运行——限流计数在进程内存，需重启后端清空。")
            print("  （本轮不计任何断言失败；这是环境因素，不是代码缺陷）")
            return 2
        # 探测成功则该账号真实存在，必须纳入清理，避免留下脏数据
        if _pb.get("code") == 200:
            _pid = ((_pb.get("data") or {}).get("user") or {}).get("id")
            if _pid:
                created_users.append(_pid)
            print("  [OK] 注册额度可用（探测账号 %s 已建，纳入清理列表）" % _probe_user)
        else:
            print("  [WARN] 探测注册未成功但非限流原因：%s" % _probe_msg[:60])

        # ============ [1] 自助注册成功路径 ============
        print("\n[1] 自助注册（成功路径）")
        _c, b = req("POST", "/auth/register", body={
            "username": reg_user, "password": "abc12345", "realName": "自助读者",
            "phone": reg_phone, "gender": 1
        })
        data = b.get("data") or {}
        user = data.get("user") or {}
        check("1.1 注册成功并返回令牌（注册即登录）",
              b.get("code") == 200 and bool(data.get("token")), str(b.get("msg"))[:50])
        if b.get("code") == 200:
            created_users.append(user.get("id"))
            _c, p = req("GET", "/profile", token=data["token"])
            check("1.2 注册返回的令牌可访问个人中心", p.get("code") == 200 and (p.get("data") or {}).get("username") == reg_user)
        check("1.3 注册角色固定为 READER（公开接口不可自选角色）",
              user.get("role") == "READER", f"role={user.get('role')}")
        reader_no = user.get("readerNo") or ""
        check("1.4 系统自动分配读者证号（R+年份+6位序号）",
              bool(re.fullmatch(r"R\d{4}\d{6}", reader_no)), f"readerNo={reader_no}")
        pwd_db = db_one(f"SELECT password FROM sys_user WHERE username='{reg_user}' AND deleted=0;")
        check("1.5 密码以 BCrypt 密文入库（非明文）",
              pwd_db is not None and pwd_db.startswith("$2"), str(pwd_db)[:12])
        check("1.6 注册写入审计（REGISTER）",
              db_one(f"SELECT COUNT(*) FROM operation_log WHERE operation='REGISTER' AND user_id={user.get('id')};") == "1")
        _c, b = req("POST", "/auth/login", body={"username": reg_user, "password": "abc12345"})
        check("1.7 注册后可用新口令登录", b.get("code") == 200, str(b.get("msg"))[:40])

        # ============ [2] 注册边界 ============
        print("\n[2] 注册边界与提权防护")
        _c, b = req("POST", "/auth/register", body={
            "username": reg_user, "password": "abc12345", "realName": "重复", "phone": "13900000001"
        })
        check("2.1 重复登录名被拒", b.get("code") == 500 and "登录名" in str(b.get("msg")), str(b.get("msg"))[:40])
        _c, b = req("POST", "/auth/register", body={
            "username": "regdup" + suffix, "password": "abc12345", "realName": "重复手机", "phone": reg_phone
        })
        check("2.2 重复手机号被拒", b.get("code") == 500 and "手机号" in str(b.get("msg")), str(b.get("msg"))[:40])
        _c, b = req("POST", "/auth/register", body={
            "username": "regweak" + suffix, "password": "abcdefgh", "realName": "弱密码", "phone": "139" + suffix + "02"
        })
        check("2.3 纯字母弱密码被拒（400）", b.get("code") == 400, str(b.get("msg"))[:40])
        _c, b = req("POST", "/auth/register", body={
            "username": "regphone" + suffix, "password": "abc12345", "realName": "坏手机", "phone": "12345"
        })
        check("2.4 非法手机号被拒（400）", b.get("code") == 400, str(b.get("msg"))[:40])
        _c, b = req("POST", "/auth/register", body={
            "username": "1bad" + suffix, "password": "abc12345", "realName": "坏登录名", "phone": "139" + suffix + "03"
        })
        check("2.5 非法登录名被拒（400）", b.get("code") == 400, str(b.get("msg"))[:40])
        # role 提权注入：DTO 不接收 role，Jackson 忽略未知字段，落库仍应为 READER
        _c, b = req("POST", "/auth/register", body={
            "username": "regrole" + suffix, "password": "abc12345", "realName": "提权测试",
            "phone": "139" + suffix + "04", "role": "ADMIN"
        })
        inject_id = ((b.get("data") or {}).get("user") or {}).get("id")
        if inject_id:
            created_users.append(inject_id)
        check("2.6 请求体注入 role=ADMIN 被忽略（落库仍 READER）",
              b.get("code") == 200 and db_one(f"SELECT role FROM sys_user WHERE id={inject_id};") == "READER",
              f"code={b.get('code')} dbrole={db_one(f'SELECT role FROM sys_user WHERE id={inject_id};')}")

        # ============ [3] 续借欠费联动 ============
        print("\n[3] 续借欠费联动（临时读者/图书/罚金，测后清理）")
        book_body = {"isbn": "978" + suffix + "0001", "title": "续借联动测试书", "author": "测试",
                     "categoryId": 1, "publisherId": 1, "totalStock": 1, "stock": 1}
        _c, b = req("POST", "/books", token=lt, body=book_body)
        book_id = db_one(f"SELECT id FROM book WHERE isbn='{book_body['isbn']}' AND deleted=0;")
        temp_uid = user.get("id") if user else None
        _c, b = req("POST", "/borrow", token=lt, body={"userId": temp_uid, "bookId": int(book_id)})
        record_id = (b.get("data") or {}).get("id") if b.get("code") == 200 else None
        check("3.1 注册读者可立即借书（额度/状态正常）", b.get("code") == 200 and record_id is not None, str(b.get("msg"))[:40])
        if record_id:
            # 直接造一笔未缴罚金（模拟馆员线下已登记但读者未缴）
            db_one(f"INSERT INTO fine_record(user_id, borrow_id, amount, type, status, remark) "
                   f"VALUES({temp_uid}, {record_id}, 0.50, 1, 1, '续借联动测试');")
            _c, b = req("POST", "/renew", token=lt, body={"recordId": int(record_id)})
            check("3.2 有未缴罚金时续借被拒", b.get("code") == 500 and "罚金" in str(b.get("msg")), str(b.get("msg"))[:40])
            fine_id = db_one(f"SELECT id FROM fine_record WHERE borrow_id={record_id} AND status=1;")
            _c, b = req("PUT", f"/fines/{fine_id}/pay", token=lt)
            check("3.3 缴清罚金", b.get("code") == 200, str(b.get("msg"))[:40])
            _c, b = req("POST", "/renew", token=lt, body={"recordId": int(record_id)})
            check("3.4 缴清后同一记录可续借", b.get("code") == 200, str(b.get("msg"))[:40])
            req("POST", "/return", token=lt, body={"recordId": int(record_id)})
            # 清理：先删罚金（已缴）与借阅流水，再删书/读者，避免外键与护栏阻挡
            db_one(f"DELETE FROM fine_record WHERE borrow_id={record_id};")
            db_one(f"DELETE FROM borrow_record WHERE id={record_id};")
            req("DELETE", f"/books/{book_id}", token=lt)
            req("DELETE", f"/users/{temp_uid}", token=at)
            created_users.remove(temp_uid)

        # ============ [4] 注册限流（会占满本套件临时后端的 IP 窗口额度，放最后） ============
        print("\n[4] 注册限流（同 IP 滑动窗口）")
        # 前面已消耗 4 次额度（探测 1 + [1] 成功 1 + [2] 重复登录名 1 + 重复手机号 1 + role 注入 1 = 5），
        # 再补足到阈值
        for i in range(4):
            uname = f"regfill{suffix}{i}"
            _c, b = req("POST", "/auth/register", body={
                "username": uname, "password": "abc12345", "realName": "限流填充",
                "phone": f"137{suffix}{i:02d}"
            })
            if b.get("code") == 200:
                created_users.append(((b.get("data") or {}).get("user") or {}).get("id"))
            else:
                print(f"  [INFO] 填充注册第 {i+1} 次返回：{str(b.get('msg'))[:40]}")
        _c, b = req("POST", "/auth/register", body={
            "username": "reglimit" + suffix, "password": "abc12345", "realName": "限流验证",
            "phone": "136" + suffix + "99"
        })
        check("4.1 同 IP 超过窗口阈值后被限流", b.get("code") == 500 and "频繁" in str(b.get("msg")), str(b.get("msg"))[:50])

        # ============ [5] 清理 ============
        print("\n[5] 清理临时账号")
        for uid in [u for u in created_users if u]:
            req("DELETE", f"/users/{uid}", token=at)
        # 清理判据必须覆盖 [0] 段探测账号（probe<suffix>）；
        left = db_one("SELECT COUNT(*) FROM sys_user WHERE deleted=0 AND ("
                      "username LIKE 'reg%{s}%' OR username LIKE 'probe{s}%');".format(s=suffix))
        check("5.1 临时注册账号已删除（逻辑删除后不再可见）", left == "0", f"left={left}")

        print("\n" + "=" * 72)
        print(f"批次 A 扩展测试完成：通过 {PASS} 项，失败 {FAIL} 项")
        print("=" * 72)
        return 0 if FAIL == 0 else 1
    finally:
        stop_backend(proc)
        # 清理临时库（只删自己的临时库，不碰 library_db）
        exe = mysql_exe()
        if exe is not None:
            try:
                subprocess.run(mysql_args(exe) + ["-e", f"DROP DATABASE IF EXISTS {DB_TMP};"],
                               capture_output=True, timeout=60)
            except Exception:
                pass
        print(f"  [OK] 已停止临时后端 :{API_PORT} 并清理临时库 {DB_TMP}")


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""LibMS 统计一致性黑盒验证工具（test/perf/stats_consistency.py）。

用途：
  独立验证后端统计接口返回值与数据库实际值是否一致（只看 HTTP 接口 + 数据库事实，
  不依赖后端内部实现）。检查项（以 DB 实际值为准，Python 本地日期与同机 JVM 同日）：
    - /stats/overview.onBorrow        == COUNT(*) WHERE status=1
    - /stats/overview.todayBorrow     == COUNT(*) WHERE borrow_date=今天
    - /stats/overview.todayReturn     == COUNT(*) WHERE status=2 AND return_date=今天
    - /stats/trend 的 values 合计     == COUNT(*) WHERE borrow_month 在 12 个月窗口内（起点 = 今天往前 11 个月的
                                          月初，终点 = 当前月；与后端口径同）
    - /borrow-records?page=1&size=10 的 total == COUNT(*)
    - 同上带 status=1 / 2 / 3 的 total == COUNT(*) WHERE status=N

用法示例：
  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf
  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check
  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check --reconcile-wait 45

安全与护栏：
  - 默认只读：仅登录（admin 与 librarian01 两个账号各一次，后端写两条 LOGIN 审计日志）与 GET 查询，不改业务数据。
  - --external-check 会在 try/finally 中直接改库：
      a) 选一条 status=2 且已还的记录（优先 return_date=今天；干净库上没有时先把最新一条已还记录临时置为
         今天构造前置并等收敛），再临时 UPDATE return_date=昨天，等 /stats/overview.todayReturn 收敛到
         DB 新值后还原原值（return_date 与 update_time 一并还原）；
      b) INSERT 一条合法的 BORROWING 借阅记录（borrow_date=今天、due_date=今天+30），等
         /borrow-records total、/stats/overview.todayBorrow、/stats/trend 合计与 DB 一致后
         DELETE 该行并等恢复。
    找不到合适记录时打印 SKIP（不算 FAIL）；还原失败必须 FAIL 并打印需人工检查的 SQL 信息。
    --external-check 须在**无写入流量**时运行：对不改变 MAX(id) 的外部 UPDATE/DELETE，后端只在空闲
    全量对账周期（默认 60 秒）重算，持续写入期间会延后。--reconcile-wait 默认 120 秒，与服务端
    libms.stats.reconcile-ms（默认 30000）无关，调大服务端周期/空闲对账间隔时须同步调大它。
  - --db 必须以 _perf 或 _test 结尾，明确拒绝 library_db（演示库）。
  - 护栏只保护直连 SQL；登录会写入 --base-url 所指向后端连接的库，运行前务必确认后端连接的就是 --db 指定的库。
    已知前端端口 5173/8088/9088 会被拒绝（须直连后端端口，如 8080）。
  - 数据库口令取环境变量 LIBMS_DB_PWD（默认 123456）；主机/端口沿用 _common
    （LIBMS_DB_HOST / LIBMS_DB_PORT）。

退出码：0 全部通过；1 存在 FAIL；2 参数/环境错误（--db 护栏、后端不可达、登录失败、
        数据库不可用等）。
"""
import argparse
import datetime
import json
import math
import os
import re
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

_HERE = os.path.dirname(os.path.abspath(__file__))
_TEST_DIR = os.path.dirname(_HERE)
if _TEST_DIR not in sys.path:
    sys.path.insert(0, _TEST_DIR)
import _common  # noqa: E402  （复用 mysql 客户端探测与账号/主机参数）

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

TOOL_VERSION = "1.0"
DEFAULT_BASE_URL = "http://127.0.0.1:8080"
DEFAULT_DB = "library_db_perf"
DEFAULT_RECONCILE_WAIT_S = 120.0
POLL_INTERVAL_S = 2.0
REQUEST_TIMEOUT_S = 10.0
ACCOUNTS = {"admin": "123456", "librarian01": "123456"}
FORBIDDEN_DB = "library_db"

# 绕过系统代理直连被测后端，避免本机代理导致 502/超时误判
_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class ToolError(Exception):
    """参数/环境类错误（由 main 打印后以退出码 2 结束）。"""


# ---------- HTTP ----------
def http_json(base_url, method, path, token=None, body=None, timeout=REQUEST_TIMEOUT_S):
    """发一次 HTTP 请求，返回 (ok, data, detail)；ok 表示 HTTP 2xx 且 JSON code == 200。"""
    url = base_url + urllib.parse.quote(path, safe="/?=&%:,")
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("token", token)
    try:
        resp = _OPENER.open(req, timeout=timeout)
        raw = resp.read()
        status = getattr(resp, "status", None) or resp.getcode()
    except urllib.error.HTTPError as e:
        try:
            e.read()
        except Exception:
            pass
        return False, None, "HTTP %s" % e.code
    except (socket.timeout, TimeoutError):
        return False, None, "timeout(>%ss)" % timeout
    except urllib.error.URLError as e:
        if isinstance(e.reason, (socket.timeout, TimeoutError)):
            return False, None, "timeout(>%ss)" % timeout
        return False, None, "conn_error: %s" % str(e.reason)[:160]
    except Exception as e:
        return False, None, "%s: %s" % (type(e).__name__, str(e)[:160])
    try:
        j = json.loads(raw.decode("utf-8"))
    except Exception:
        return False, None, "响应非 JSON（HTTP %s）" % status
    if not isinstance(j, dict) or j.get("code") != 200:
        code = j.get("code") if isinstance(j, dict) else None
        msg = j.get("msg") if isinstance(j, dict) else ""
        return False, None, "HTTP %s code=%s msg=%s" % (status, code, str(msg)[:120])
    return True, j.get("data"), None


def login(base_url, username, password):
    """POST /auth/login 取 data.token；失败抛 ToolError（环境错误 → exit 2）。"""
    ok, data, detail = http_json(base_url, "POST", "/auth/login",
                                 body={"username": username, "password": password})
    if not ok:
        raise ToolError("登录失败（账号 %s）：%s。请确认后端已启动且 --base-url 指向后端端口"
                        "（示例 http://127.0.0.1:8080，不是前端端口 5173/8088/9088）"
                        % (username, detail))
    token = data.get("token") if isinstance(data, dict) else None
    if not token:
        raise ToolError("登录响应缺少 data.token（账号 %s）" % username)
    return token


def as_int(value):
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    if isinstance(value, str):
        try:
            return int(value.strip())
        except ValueError:
            return None
    return None


def fetch_overview(base_url, token):
    """GET /stats/overview；返回 (dict|None, err)。"""
    ok, data, detail = http_json(base_url, "GET", "/stats/overview", token=token)
    if not ok:
        return None, detail
    if not isinstance(data, dict):
        return None, "响应 data 不是对象"
    return data, None


def fetch_trend_sum(base_url, token):
    """GET /stats/trend，返回 data.values 的合计；返回 (int|None, err)。"""
    ok, data, detail = http_json(base_url, "GET", "/stats/trend", token=token)
    if not ok:
        return None, detail
    values = data.get("values") if isinstance(data, dict) else None
    if not isinstance(values, list):
        return None, "响应 data.values 缺失或不是数组"
    total = 0
    for v in values:
        iv = as_int(v)
        if iv is None:
            return None, "data.values 含非整数值：%r" % (v,)
        total += iv
    return total, None


def fetch_records_total(base_url, token, status=None):
    """GET /borrow-records?page=1&size=10[&status=N]，返回 data.total；返回 (int|None, err)。"""
    path = "/borrow-records?page=1&size=10"
    if status is not None:
        path += "&status=%d" % status
    ok, data, detail = http_json(base_url, "GET", path, token=token)
    if not ok:
        return None, detail
    total = as_int(data.get("total")) if isinstance(data, dict) else None
    if total is None:
        return None, "响应 data.total 缺失或非整数"
    return total, None


# ---------- 数据库 ----------
def run_sql(db, sql, timeout=30):
    """在指定库执行一条或多条 SQL；返回 (ok, stdout, err)。"""
    exe = _common.mysql_exe()
    if exe is None:
        return False, "", "未找到 mysql 客户端（PATH 或 MySQL 8.0 默认安装路径）"
    cmd = _common.mysql_args(exe) + ["--default-character-set=utf8mb4", "-N", "-B", "-e",
                                     "USE `%s`; %s" % (db, sql)]
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                           errors="replace", timeout=timeout)
    except FileNotFoundError:
        return False, "", "找不到 mysql 客户端可执行文件：%r" % exe
    except Exception as e:
        return False, "", "mysql 执行异常：%s" % e
    if r.returncode != 0:
        lines = [ln.strip() for ln in (r.stderr or "").splitlines() if ln.strip()]
        lines = [ln for ln in lines if "Using a password on the command line" not in ln]
        return False, "", ("; ".join(lines)[:300] or ("mysql 退出码 %d" % r.returncode))
    return True, (r.stdout or "").strip(), ""


def db_count(db, where_sql=""):
    """SELECT COUNT(*) FROM borrow_record [WHERE ...]；失败抛 ToolError。"""
    sql = "SELECT COUNT(*) FROM borrow_record"
    if where_sql:
        sql += " WHERE " + where_sql
    sql += ";"
    ok, out, err = run_sql(db, sql)
    if not ok:
        raise ToolError("数据库查询失败（`%s`）：%s" % (sql, err))
    lines = [ln.strip() for ln in out.splitlines() if ln.strip()]
    try:
        return int(lines[-1])
    except Exception:
        raise ToolError("数据库查询结果无法解析（`%s`）：%r" % (sql, out[:120]))


def check_db(db):
    ok, _out, err = run_sql(db, "SELECT 1;")
    if not ok:
        raise ToolError("无法连接数据库 `%s`：%s" % (db, err))


# ---------- 参数校验 ----------
def validate_db_name(name):
    if not name:
        raise ToolError("--db 不能为空；请使用专用库 library_db_perf 或 *_test")
    if name == FORBIDDEN_DB:
        raise ToolError("禁止对演示库 library_db 运行；请使用专用库 library_db_perf 或 *_test")
    if not re.fullmatch(r"[A-Za-z0-9_]+", name):
        raise ToolError("--db 非法（只允许字母/数字/下划线）：%r" % name)
    if not (name.endswith("_perf") or name.endswith("_test")):
        raise ToolError("--db 必须以 _perf 或 _test 结尾（当前：%s）；禁止 library_db" % name)


def normalize_base_url(url):
    u = (url or "").strip().rstrip("/")
    parsed = urllib.parse.urlparse(u)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ToolError("--base-url 非法：%r（示例：http://127.0.0.1:8080）" % url)
    try:
        port = parsed.port
    except ValueError:
        raise ToolError("--base-url 端口非法：%r" % url)
    if port in (5173, 8088, 9088):
        raise ToolError("--base-url 指向前端端口 %s；统计脚本必须直连后端（如 http://127.0.0.1:8080）" % port)
    return u


# ---------- 日期口径 ----------
def local_today():
    return datetime.date.today()


def trend_start_month(today):
    """12 个月窗口起点 = 今天往前 11 个月的月初（与后端 LocalDate.now().minusMonths(11)
    .withDayOfMonth(1) 同源），返回 YYYY-MM。"""
    months = today.year * 12 + (today.month - 1) - 11
    y, m = divmod(months, 12)
    return "%04d-%02d" % (y, m + 1)


def trend_where(today):
    """与后端 12 个月趋势窗口等价的 WHERE：borrow_month 介于起点与当前月（含）。"""
    cur = "%04d-%02d" % (today.year, today.month)
    return "borrow_month BETWEEN '%s' AND '%s'" % (trend_start_month(today), cur)


# ---------- 结果输出 ----------
class Report:
    def __init__(self):
        self.passed = 0
        self.failed = 0
        self.skipped = 0

    def ok(self, name, detail=""):
        self.passed += 1
        print("[OK]   %-34s %s" % (name, detail))

    def fail(self, name, detail=""):
        self.failed += 1
        print("[FAIL] %-34s %s" % (name, detail))

    def skip(self, name, detail=""):
        self.skipped += 1
        print("[SKIP] %-34s %s" % (name, detail))


def compare_value(res, name, api_val, db_val, api_err=None, extra=""):
    if api_err:
        res.fail(name, "api=ERROR(%s) db=%s%s" % (api_err, db_val, extra))
        return
    if api_val is None:
        res.fail(name, "api=缺失/非整数 db=%s%s" % (db_val, extra))
        return
    if api_val != db_val:
        res.fail(name, "api=%s db=%s（差 %+d）%s" % (api_val, db_val, api_val - db_val, extra))
        return
    res.ok(name, "api=%s db=%s%s" % (api_val, db_val, extra))


def poll_until_ok(probe, wait_s, interval=POLL_INTERVAL_S):
    """轮询 probe() -> (done: bool, snapshot) 直到 done 或超时。

    返回 (ok, elapsed_s, snapshot, attempts)；首次探测立即执行，之后每 interval 秒一次。
    """
    t0 = time.monotonic()
    attempts = 0
    snap = None
    while True:
        attempts += 1
        done, snap = probe()
        elapsed = time.monotonic() - t0
        if done:
            return True, elapsed, snap, attempts
        if elapsed >= wait_s:
            return False, elapsed, snap, attempts
        time.sleep(min(interval, max(0.0, wait_s - elapsed)))


def fmt_snap(snap, targets):
    parts = []
    for key in ("total", "todayBorrow", "trend"):
        if isinstance(snap, dict):
            val, err = snap.get(key, (None, "无结果"))
        else:
            val, err = None, "无结果"
        if err:
            parts.append("%s=ERROR(%s)" % (key, err))
        else:
            parts.append("%s=%s(期望%s)" % (key, val, targets[key]))
    return ", ".join(parts)


# ---------- 默认只读对比 ----------
def run_readonly(base_url, db, tokens, res):
    today = local_today()
    today_s = today.isoformat()
    start_month = trend_start_month(today)

    db_on_borrow = db_count(db, "status = 1")
    db_today_borrow = db_count(db, "borrow_date = '%s'" % today_s)
    db_today_return = db_count(db, "status = 2 AND return_date = '%s'" % today_s)
    db_trend = db_count(db, trend_where(today))
    db_total = db_count(db)
    db_status2 = db_count(db, "status = 2")
    db_status3 = db_count(db, "status = 3")

    admin_tok = tokens["admin"]
    lib_tok = tokens["librarian01"]

    overview, ov_err = fetch_overview(base_url, admin_tok)
    if overview is None:
        compare_value(res, "overview.onBorrow", None, db_on_borrow, api_err=ov_err)
        compare_value(res, "overview.todayBorrow", None, db_today_borrow, api_err=ov_err)
        compare_value(res, "overview.todayReturn", None, db_today_return, api_err=ov_err)
    else:
        compare_value(res, "overview.onBorrow", as_int(overview.get("onBorrow")), db_on_borrow)
        compare_value(res, "overview.todayBorrow", as_int(overview.get("todayBorrow")), db_today_borrow)
        compare_value(res, "overview.todayReturn", as_int(overview.get("todayReturn")), db_today_return)

    trend_sum, trend_err = fetch_trend_sum(base_url, admin_tok)
    compare_value(res, "trend.sum(values)", trend_sum, db_trend, api_err=trend_err,
                  extra="（窗口起点 %s）" % start_month)

    total, err = fetch_records_total(base_url, lib_tok)
    compare_value(res, "borrow-records.total", total, db_total, api_err=err)
    total1, err1 = fetch_records_total(base_url, lib_tok, status=1)
    compare_value(res, "borrow-records.total[status=1]", total1, db_on_borrow, api_err=err1)
    total2, err2 = fetch_records_total(base_url, lib_tok, status=2)
    compare_value(res, "borrow-records.total[status=2]", total2, db_status2, api_err=err2)
    total3, err3 = fetch_records_total(base_url, lib_tok, status=3)
    compare_value(res, "borrow-records.total[status=3]", total3, db_status3, api_err=err3)


# ---------- --external-check ----------
def _probe_today_return(base_url, tokens, target, wait_s):
    def probe():
        data, e = fetch_overview(base_url, tokens["admin"])
        if data is None:
            return False, {"value": None, "err": e}
        v = as_int(data.get("todayReturn"))
        if v is None:
            return False, {"value": None, "err": "overview.todayReturn 缺失/非整数"}
        return v == target, {"value": v, "err": None}
    return poll_until_ok(probe, wait_s)


def _fmt_probe_value(snap):
    if isinstance(snap, dict) and snap.get("err"):
        return "ERROR(%s)" % snap["err"]
    return str(snap.get("value") if isinstance(snap, dict) else None)


def external_case_a(base_url, db, tokens, wait_s, res):
    """a) 先确保存在一条 return_date=今天的已还记录（没有就临时构造并等统计收敛），
    再把它改为昨天，等 todayReturn 收敛后还原最初的 return_date 与 update_time。"""
    today = local_today()
    today_s = today.isoformat()
    yesterday_s = (today - datetime.timedelta(days=1)).isoformat()

    ok, out, err = run_sql(
        db,
        "SELECT id, return_date, update_time FROM borrow_record "
        "WHERE status = 2 AND return_date = '%s' ORDER BY id DESC LIMIT 1;" % today_s)
    if not ok:
        raise ToolError("查询候选借阅记录失败：%s" % err)
    fallback = not out
    if fallback:
        ok, out, err = run_sql(
            db,
            "SELECT id, return_date, update_time FROM borrow_record "
            "WHERE status = 2 AND return_date IS NOT NULL ORDER BY id DESC LIMIT 1;")
        if not ok:
            raise ToolError("查询候选借阅记录失败：%s" % err)
        if not out:
            res.skip("external.a", "没有任何 status=2 且 return_date 非空的记录，无法验证 todayReturn 收敛")
            return
    first = out.splitlines()[0].split("	")
    if len(first) < 3:
        raise ToolError("候选借阅记录解析失败：%r" % out[:120])
    try:
        rec_id = int(first[0])
    except Exception:
        raise ToolError("候选借阅记录解析失败：%r" % out[:120])
    orig_return = first[1].strip()
    orig_update = first[2].strip()

    restore_sql = (
        "UPDATE borrow_record SET return_date = '%s', update_time = '%s' WHERE id = %d;"
        % (orig_return, orig_update, rec_id))

    def restore_and_verify():
        ok, _o, err2 = run_sql(db, restore_sql)
        if not ok:
            return False, "还原 UPDATE 失败：%s；需人工检查并执行：%s" % (err2, restore_sql)
        ok2, out2, err3 = run_sql(db, "SELECT return_date, update_time FROM borrow_record WHERE id = %d;" % rec_id)
        got = out2.strip() if ok2 else None
        want = "%s\t%s" % (orig_return, orig_update)
        if ok2 and got == want:
            return True, "已还原 borrow_record id=%d return_date=%s update_time=%s" % (rec_id, orig_return, orig_update)
        return False, ("还原校验失败：id=%d 期望 return_date=%s update_time=%s，实际=%r%s；需人工检查并执行：%s"
                       % (rec_id, orig_return, orig_update, got, ("（%s）" % err3) if err3 else "", restore_sql))

    seeded = False
    mutated = False
    restore_flag = False
    restore_detail = ""
    try:
        try:
            if fallback:
                ok, _o, err2 = run_sql(
                    db, "UPDATE borrow_record SET return_date = '%s', update_time = '%s' WHERE id = %d;"
                        % (today_s, orig_update, rec_id))
                if not ok:
                    res.fail("external.a.seed", "构造当日已还前置失败：%s" % err2)
                else:
                    seeded = True
                    print("  [a] 无当日已还记录；选取 borrow_record id=%d（原 return_date=%s）→ 先临时置为 %s"
                          % (rec_id, orig_return, today_s))
                    expect_seed = db_count(db, "status = 2 AND return_date = '%s'" % today_s)
                    seed_ok, seed_el, snap_seed, _a = _probe_today_return(base_url, tokens, expect_seed, wait_s)
                    if seed_ok:
                        res.ok("external.a.seed", "接口 todayReturn 已收敛到 %d（%.1fs）" % (expect_seed, seed_el))
                    else:
                        res.fail("external.a.seed", "构造前置后 todayReturn 未在 %.1fs 内收敛到 DB 值 %d（当前 %s）"
                                 % (wait_s, expect_seed, _fmt_probe_value(snap_seed)))

            if not fallback or seeded:
                before_db = db_count(db, "status = 2 AND return_date = '%s'" % today_s)
                print("  [a] 选取 borrow_record id=%d（原 return_date=%s）→ 临时改为 %s"
                      % (rec_id, orig_return, yesterday_s))
                update_sql = ("UPDATE borrow_record SET return_date = '%s', update_time = '%s' WHERE id = %d;"
                              % (yesterday_s, orig_update, rec_id))
                ok, _o, err2 = run_sql(db, update_sql)
                if not ok:
                    res.fail("external.a.mutate", "UPDATE 失败：%s" % err2)
                else:
                    ok_chk, out_chk, err_chk = run_sql(db, "SELECT return_date FROM borrow_record WHERE id = %d;" % rec_id)
                    if not ok_chk or out_chk.strip() != yesterday_s:
                        res.fail("external.a.mutate", "UPDATE 后回查不符：期望 return_date=%s，实际=%r%s"
                                 % (yesterday_s, out_chk.strip() if ok_chk else None, ("（%s）" % err_chk) if err_chk else ""))
                    else:
                        mutated = True
                        after_db = db_count(db, "status = 2 AND return_date = '%s'" % today_s)
                        print("      DB todayReturn: %d -> %d（期望统计接口收敛到 %d）"
                              % (before_db, after_db, after_db))
                        conv_ok, elapsed, snap, _att = _probe_today_return(base_url, tokens, after_db, wait_s)
                        if conv_ok:
                            res.ok("external.a.converge",
                                   "overview.todayReturn=%d 与 DB 新值一致（%.1fs）" % (after_db, elapsed))
                        else:
                            res.fail("external.a.converge",
                                     "overview.todayReturn=%s 未在 %.1fs 内收敛到 DB 新值 %d（变更前 %d）"
                                     % (_fmt_probe_value(snap), wait_s, after_db, before_db))
        except Exception as e:
            res.fail("external.a.error", "执行异常：%s: %s" % (type(e).__name__, e))
    finally:
        restore_flag, restore_detail = restore_and_verify()
    if not restore_flag:
        res.fail("external.a.restore", restore_detail)
        return
    if not mutated:
        return
    res.ok("external.a.restore", restore_detail)

    back_db = db_count(db, "status = 2 AND return_date = '%s'" % today_s)
    back_ok, elapsed, snap, _att = _probe_today_return(base_url, tokens, back_db, wait_s)
    if back_ok:
        res.ok("external.a.recover", "overview.todayReturn 已恢复为 %d（%.1fs）" % (back_db, elapsed))
    else:
        res.fail("external.a.recover",
                 "还原后 overview.todayReturn=%s 未在 %.1fs 内恢复为 %d" % (_fmt_probe_value(snap), wait_s, back_db))


def external_case_b(base_url, db, tokens, wait_s, res):
    """b) 临时 INSERT 一条在借记录，等 total/todayBorrow/trend 收敛后 DELETE 并等恢复。"""
    today = local_today()
    today_s = today.isoformat()
    due_s = (today + datetime.timedelta(days=30)).isoformat()
    start_month = trend_start_month(today)

    ok, out, err = run_sql(db, "SELECT id FROM sys_user ORDER BY id LIMIT 1;")
    if not ok:
        raise ToolError("查询 sys_user 失败：%s" % err)
    user_id = out.splitlines()[0].strip() if out else ""
    ok, out, err = run_sql(db, "SELECT id FROM book ORDER BY id LIMIT 1;")
    if not ok:
        raise ToolError("查询 book 失败：%s" % err)
    book_id = out.splitlines()[0].strip() if out else ""
    if not user_id.isdigit() or not book_id.isdigit():
        res.skip("external.b",
                 "缺少可用的 sys_user / book 记录（user_id=%r, book_id=%r），跳过" % (user_id, book_id))
        return

    before = {
        "total": db_count(db),
        "todayBorrow": db_count(db, "borrow_date = '%s'" % today_s),
        "trend": db_count(db, trend_where(today)),
    }
    insert_sql = (
        "INSERT INTO borrow_record "
        "(user_id, book_id, borrow_date, due_date, return_date, status, renew_count, create_time, update_time) "
        "VALUES (%s, %s, '%s', '%s', NULL, 1, 0, NOW(), NOW()); SELECT LAST_INSERT_ID();"
        % (user_id, book_id, today_s, due_s))

    def make_probe(targets):
        def probe():
            snap = {}
            ov, ov_err = fetch_overview(base_url, tokens["admin"])
            if ov is None:
                snap["todayBorrow"] = (None, ov_err)
            else:
                v = as_int(ov.get("todayBorrow"))
                snap["todayBorrow"] = (v, None if v is not None else "overview.todayBorrow 缺失/非整数")
            trend_val, trend_err = fetch_trend_sum(base_url, tokens["admin"])
            snap["trend"] = (trend_val, trend_err)
            total_val, total_err = fetch_records_total(base_url, tokens["librarian01"])
            snap["total"] = (total_val, total_err)
            done = True
            for key, target in targets.items():
                val, e = snap.get(key, (None, "缺失"))
                if e is not None or val != target:
                    done = False
            return done, snap
        return probe

    inserted_id = None
    deleted = False
    delete_detail = ""

    try:
        try:
            ok, out, err = run_sql(db, insert_sql)
            if not ok:
                res.fail("external.b.insert", "INSERT 失败：%s" % err)
            else:
                lines = [ln.strip() for ln in out.splitlines() if ln.strip()]
                raw_id = lines[-1] if lines else ""
                if not raw_id.isdigit():
                    res.fail("external.b.insert",
                             "INSERT 成功但未取到 LAST_INSERT_ID：%r；需人工检查是否残留临时记录"
                             "（user_id=%s, book_id=%s, borrow_date=%s, due_date=%s, status=1）"
                             % (out[:120], user_id, book_id, today_s, due_s))
                else:
                    inserted_id = int(raw_id)
                    print("  [b] 插入临时 borrow_record id=%d（user_id=%s, book_id=%s, borrow_date=%s, due_date=%s, status=1）"
                          % (inserted_id, user_id, book_id, today_s, due_s))
                    after = {
                        "total": db_count(db),
                        "todayBorrow": db_count(db, "borrow_date = '%s'" % today_s),
                        "trend": db_count(db, trend_where(today)),
                    }
                    print("      DB total: %d -> %d, todayBorrow: %d -> %d, trend: %d -> %d（期望统计接口收敛到新值）"
                          % (before["total"], after["total"], before["todayBorrow"], after["todayBorrow"],
                             before["trend"], after["trend"]))
                    conv_ok, elapsed, snap, _att = poll_until_ok(make_probe(after), wait_s)
                    if conv_ok:
                        res.ok("external.b.converge",
                               "total=%d, todayBorrow=%d, trend=%d 已与 DB 新值一致（%.1fs）"
                               % (after["total"], after["todayBorrow"], after["trend"], elapsed))
                    else:
                        res.fail("external.b.converge",
                                 "未在 %.1fs 内收敛：%s" % (wait_s, fmt_snap(snap, after)))
        except Exception as e:
            res.fail("external.b.error", "执行异常：%s: %s" % (type(e).__name__, e))
    finally:
        if inserted_id is not None:
            del_sql = "DELETE FROM borrow_record WHERE id = %d;" % inserted_id
            ok, _out, err = run_sql(db, del_sql)
            if ok:
                ok2, out2, err2 = run_sql(db, "SELECT COUNT(*) FROM borrow_record WHERE id = %d;" % inserted_id)
                cnt = out2.strip() if ok2 else None
                if ok2 and cnt == "0":
                    deleted = True
                    delete_detail = "已删除临时 borrow_record id=%d" % inserted_id
                else:
                    delete_detail = ("删除校验失败：id=%d 仍存在（COUNT=%r%s）；需人工检查并执行：%s"
                                     % (inserted_id, cnt, ("（%s）" % err2) if err2 else "", del_sql))
            else:
                delete_detail = "DELETE 失败：%s；需人工检查并执行：%s" % (err, del_sql)

    if inserted_id is None:
        return
    if not deleted:
        res.fail("external.b.delete", delete_detail)
        return
    res.ok("external.b.delete", delete_detail)

    # DELETE 后等统计接口恢复一致
    after_del = {
        "total": db_count(db),
        "todayBorrow": db_count(db, "borrow_date = '%s'" % today_s),
        "trend": db_count(db, trend_where(today)),
    }
    rec_ok, elapsed, snap, _att = poll_until_ok(make_probe(after_del), wait_s)
    if rec_ok:
        res.ok("external.b.recover",
               "total=%d, todayBorrow=%d, trend=%d 已恢复一致（%.1fs）"
               % (after_del["total"], after_del["todayBorrow"], after_del["trend"], elapsed))
    else:
        res.fail("external.b.recover",
                 "未在 %.1fs 内恢复一致：%s" % (wait_s, fmt_snap(snap, after_del)))


def print_summary(res, db, today):
    total = res.passed + res.failed
    print("SUMMARY: %d/%d OK, %d FAIL, %d SKIP (db=%s, today=%s, trend_start=%s)" % (
        res.passed, total, res.failed, res.skipped, db, today.isoformat(), trend_start_month(today)))


def build_parser():
    ap = argparse.ArgumentParser(
        description="LibMS 统计一致性黑盒验证工具：对比 /stats/overview、/stats/trend、/borrow-records 与数据库实际值",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="示例：\n"
               "  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf\n"
               "  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check\n"
               "  python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check --reconcile-wait 120\n"
               "\n"
               "退出码：0 全部通过；1 存在 FAIL；2 参数或环境错误（--db 护栏/后端不可达/登录失败/数据库不可用）。\n"
               "安全：--db 必须以 _perf 或 _test 结尾，禁止 library_db；默认只读；--external-check 会临时直接改库并在 finally 中还原。")
    ap.add_argument("--base-url", default=DEFAULT_BASE_URL,
                    help="后端地址（默认 %s；不要用前端端口 5173/8088/9088）" % DEFAULT_BASE_URL)
    ap.add_argument("--db", default=DEFAULT_DB,
                    help="专用数据库名（默认 %s；必须以 _perf 或 _test 结尾，禁止 library_db）" % DEFAULT_DB)
    ap.add_argument("--external-check", action="store_true",
                    help="额外执行直接 SQL 变更（改 return_date / INSERT 临时借阅记录）并轮询统计接口直到与 DB 一致，"
                         "每项在 try/finally 中还原原值/删除临时行")
    ap.add_argument("--reconcile-wait", type=float, default=DEFAULT_RECONCILE_WAIT_S,
                    help="--external-check 每项等待收敛的最长秒数（默认 %.0f；每 %.0f 秒轮询一次）"
                         % (DEFAULT_RECONCILE_WAIT_S, POLL_INTERVAL_S))
    return ap


def main(argv=None):
    args = build_parser().parse_args(argv)

    try:
        base_url = normalize_base_url(args.base_url)
        validate_db_name(args.db)
        if not math.isfinite(args.reconcile_wait) or args.reconcile_wait <= 0:
            raise ToolError("--reconcile-wait 必须大于 0（当前：%s）" % args.reconcile_wait)
        if _common.mysql_exe() is None:
            raise ToolError("未找到 mysql 客户端，无法直连数据库核对")
        check_db(args.db)
        tokens = {
            "admin": login(base_url, "admin", ACCOUNTS["admin"]),
            "librarian01": login(base_url, "librarian01", ACCOUNTS["librarian01"]),
        }
    except ToolError as e:
        print("ERROR: %s" % e, file=sys.stderr)
        return 2

    today = local_today()
    print("LibMS 统计一致性验证（db=%s, base_url=%s）" % (args.db, base_url))
    print("日期基准：today=%s（Python 本地日期，与 JVM 同机同日）；trend 窗口起点=%s（YYYY-MM）"
          % (today.isoformat(), trend_start_month(today)))
    print("")

    res = Report()
    try:
        run_readonly(base_url, args.db, tokens, res)
        if args.external_check:
            print("")
            print("== --external-check：直接 SQL 变更 → 每 %.0fs 轮询统计接口直到与 DB 新值一致（最多 %.1fs）=="
                  % (POLL_INTERVAL_S, args.reconcile_wait))
            external_case_a(base_url, args.db, tokens, args.reconcile_wait, res)
            external_case_b(base_url, args.db, tokens, args.reconcile_wait, res)
    except ToolError as e:
        print("")
        print_summary(res, args.db, today)
        print("ERROR: %s" % e, file=sys.stderr)
        return 2

    print("")
    print_summary(res, args.db, today)
    return 1 if res.failed else 0


if __name__ == "__main__":
    sys.exit(main())

# -*- coding: utf-8 -*-
"""LibMS 统一性能压测 runner（test/perf/run_perf.py）。

用途：按 docs/22_性能口径与压测指南.md 的口径，对运行中的 LibMS 后端发起持续并发负载
      （默认只读接口；加 --writes 后按权重混入两种写子任务：借书→续借→还书 权重 12 +
      预约→取消 权重 8，读:写 = 80:20），
      输出环境指纹 + 吞吐/错误率/延迟分位数（p50/p95/p99）+ soak 分段漂移，
      生成 summary.json 与 summary.md。

用法示例：
  python test/perf/run_perf.py --profile light --env-desc "2C4G 本机"
  python test/perf/run_perf.py --profile medium --concurrency 40 --duration 60s
  python test/perf/run_perf.py --profile soak --duration 30m --env-desc "2C2G (Docker 限额模拟)"
  python test/perf/run_perf.py --profile light --dry-run    # 只看计划，不联网/不写文件
  python test/perf/run_perf.py --profile light --dry-run --writes    # 查看写负载计划（不联网）
  python test/perf/run_perf.py --profile light --writes --data-profile M    # 混入借还续 + 预约取消写负载

前置：
  1. 后端已启动（默认 --base-url http://127.0.0.1:8080；不要用前端端口 5173/8088/9088）
  2. 数据档：S=docs/04 种子；M/L 先跑 test/perf/seed_perf.py --profile M|L 造数
  3. 账号 admin / librarian01（口令 123456，与 docs/04 种子一致；如改过口令请改本脚本 ACCOUNTS）
  4. --writes 需要 seed_perf.py --profile M/L 的产物（perf_reader_0001.. 读者 + 书名含「性能测试」的可借图书；
     预约/取消用 perf_reader_* 读者本人令牌，口令同为 123456；借书书池 page=1、预约书池 page=2 不相交）

负载与安全：
  - 默认全部为只读接口（GET /books、/borrow-records、/stats/overview、/stats/trend）+ 登录取令牌；
    不调用任何业务写接口。
  - 可选 --writes（默认关）：读接口权重按比例缩放到 80（24/12/20/12/12），写负载合计权重 20 拆为两种子任务：
    A「借书→续借→还书」权重 12（POST /borrow → 成功拿到 data.id 才 POST /renew → 无论续借成败都 POST /return；
      librarian01 账号；续借失败不重试；还书失败补偿重试 1 次）；
    B「预约→取消」权重 8（读者本人 token perf_reader_%04d：POST /reservations → 成功拿到 data.id 才
      DELETE /reservations/{id}；预约失败不取消不重试；取消失败补偿重试 1 次）。
    会真实写入 borrow_record / reservation / notification / operation_log（读者在借数借书→续借→还书后回到 0，
    book.borrow_count 累计 +1，续借次数=1；预约→取消写入并取消预约记录、产生 RESERVE/RESERVE_CANCEL 日志与站内通知），
    仅用于专用库（library_db_perf / *_perf），请勿对演示库运行。
  - 登录成功会由后端写一条 operation_log（LOGIN）审计记录，属认证路径固有行为；负载中每 60s 重新登录刷新令牌。
  - firstscreen（首屏 FCP/LCP）尚未实现：--profile firstscreen 会明确提示并以非 0 退出，不产出占位数字。
"""
import argparse
import array
import bisect
import datetime
import json
import os
import random
import socket
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import perf_common as PC

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

TOOL_VERSION = "1.0"
DEFAULT_BASE_URL = "http://127.0.0.1:8080"
DEFAULT_SEED = 20261217
DEFAULT_RELOGIN_INTERVAL_S = 60.0
REQUEST_TIMEOUT_S = 30.0
ACCOUNTS = {"admin": "123456", "librarian01": "123456"}
FRONTEND_PORTS = {5173, 8088, 9088}
PROFILE_DEFAULTS = {
    "light": {"duration": "30s", "concurrency": 8},
    "medium": {"duration": "60s", "concurrency": 40},
    "soak": {"duration": "30m", "concurrency": 20},
}
# 只读接口（均取自 test/perf/bench_api.py 已验证的路径与角色；权重合计 100）
ENDPOINTS = [
    {"name": "GET /books?page=1&size=10", "method": "GET", "path": "/books?page=1&size=10",
     "account": "librarian01", "weight": 30},
    {"name": "GET /books?page=1&size=10&keyword=性能测试", "method": "GET",
     "path": "/books?page=1&size=10&keyword=性能测试", "account": "librarian01", "weight": 15},
    {"name": "GET /borrow-records?page=1&size=10", "method": "GET", "path": "/borrow-records?page=1&size=10",
     "account": "librarian01", "weight": 25},
    {"name": "GET /stats/overview", "method": "GET", "path": "/stats/overview", "account": "admin", "weight": 15},
    {"name": "GET /stats/trend", "method": "GET", "path": "/stats/trend", "account": "admin", "weight": 15},
]
DATA_PROFILE_DESC = {
    "S": "S 演示种子（docs/04：6 书 / 6 用户 / 8 借阅 / 3 日志；预约与通知为空）",
    "M": "M 中规模（seed_perf.py --profile M：5000 书 / 2000 读者 / 50000 借阅 / 200000 operation_log）",
    "L": "L 大规模（seed_perf.py --profile L：20000 书 / 5000 读者 / 100000 借阅 / 500000 operation_log）",
}
UNSPECIFIED_DATA_DESC = "未声明（本工具不校验数据库实际行数；请按实际数据档用 --data-profile S|M|L 标注）"

# —— 写负载（--writes，默认关）：读:写 = 80:20 ——
# 读接口相对权重不变（30/15/25/15/15 按比例缩放到 80 → 24/12/20/12/12）；
# 写负载合计权重 20 拆为两种子任务：借书→续借→还书 权重 12 + 预约→取消 权重 8
# （不会单独选中某个写接口）；WRITE_ENDPOINTS 的 5 个写端点展示权重各 4（合计 20）
# 仅用于 by_endpoint/summary.md 展示。
READ_WEIGHT_WRITES = 80
WRITE_PAIR_WEIGHT = 20
WRITE_BORROW_CYCLE_WEIGHT = 12
WRITE_RESERVE_CYCLE_WEIGHT = 8
WRITE_ENDPOINTS = [
    {"name": "POST /borrow", "method": "POST", "path": "/borrow", "account": "librarian01",
     "weight": 4, "write": True},
    {"name": "POST /renew", "method": "POST", "path": "/renew", "account": "librarian01",
     "weight": 4, "write": True},
    {"name": "POST /return", "method": "POST", "path": "/return", "account": "librarian01",
     "weight": 4, "write": True},
    {"name": "POST /reservations", "method": "POST", "path": "/reservations", "account": "perf_reader_*",
     "weight": 4, "write": True},
    {"name": "DELETE /reservations/{id}", "method": "DELETE", "path": "/reservations/{id}",
     "account": "perf_reader_*", "weight": 4, "write": True},
]
PERF_BOOK_KEYWORD = "性能测试"
PERF_BOOK_POOL_SIZE = 200
RESERVE_BOOK_PAGE = 2
PERF_READER_USERNAME = "perf_reader_%04d"
PERF_READER_NO = "PR%08d"
PERF_READER_PASSWORD = "123456"


def endpoints_for(writes_enabled):
    """返回本次运行的接口清单。

    - 只读模式：直接返回原 ENDPOINTS（对象、顺序、权重与旧版完全一致，不新增字段）；
    - 写模式：读接口权重按 80/100 等比缩放（24/12/20/12/12）+ 五个写接口
      （POST /borrow、POST /renew、POST /return、POST /reservations、DELETE /reservations/{id}，
      weight 各 4 合计 20，write=True；仅展示权重）。
    """
    if not writes_enabled:
        return ENDPOINTS
    endpoints = []
    for e in ENDPOINTS:
        d = dict(e)
        d["weight"] = int(round(e["weight"] * READ_WEIGHT_WRITES / 100.0))
        endpoints.append(d)
    endpoints.extend(dict(w) for w in WRITE_ENDPOINTS)
    return endpoints


def build_tasks(writes_enabled):
    """返回 (tasks, endpoints)：tasks 是加权随机选择的单元，endpoints 是报告用的接口清单。

    - 只读模式：tasks = 5 个读接口任务（权重 30/15/25/15/15，与旧版逐项一致）；
    - 写模式：tasks = 5 个读接口任务（权重 80 等比缩放：24/12/20/12/12，合计 80）
      + 两种写子任务（合计 20）：write_borrow_cycle 权重 12（借书→续借→还书）+
      write_reserve_cycle 权重 8（预约→取消）。
    """
    endpoints = endpoints_for(writes_enabled)
    if not writes_enabled:
        return ([{"kind": "read", "endpoint": e, "weight": e["weight"]} for e in endpoints], endpoints)
    tasks = [{"kind": "read", "endpoint": e, "weight": e["weight"]}
             for e in endpoints if not e.get("write")]
    tasks.append({"kind": "write_borrow_cycle", "weight": WRITE_BORROW_CYCLE_WEIGHT})
    tasks.append({"kind": "write_reserve_cycle", "weight": WRITE_RESERVE_CYCLE_WEIGHT})
    return tasks, endpoints


# 绕过系统代理直连被测后端，避免本机代理导致 502/超时误判
_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class PerfError(Exception):
    """可预期的用户侧错误（后端不可达、登录失败等），由 main 打印后以退出码 2 结束。"""


def do_request_full(base_url, method, path, token=None, body=None, timeout=REQUEST_TIMEOUT_S):
    """发一次 HTTP 请求并判定成功/失败，额外返回解析后的 JSON（payload）。

    返回 (ok, ms, http_status, err_type, detail, biz_code, payload)。
    除 payload 外与 do_request 的判定口径完全一致；写负载需要读取 POST /borrow 的 data.id，
    以及预检时解析 /readers、/books 的响应。
    """
    url = base_url + urllib.parse.quote(path, safe="/?=&%:,")
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("token", token)
    t0 = time.perf_counter()
    try:
        resp = _OPENER.open(req, timeout=timeout)
        raw = resp.read()
        ms = (time.perf_counter() - t0) * 1000.0
        status = getattr(resp, "status", None) or resp.getcode()
        try:
            j = json.loads(raw.decode("utf-8"))
        except Exception:
            return (False, ms, status, "bad_json", "响应非 JSON（HTTP %s）" % status, None, None)
        code = j.get("code") if isinstance(j, dict) else None
        if code == 200:
            return (True, ms, status, None, None, 200, j)
        msg = j.get("msg") if isinstance(j, dict) else None
        return (False, ms, status, "biz_code", "HTTP %s code=%s msg=%s" % (status, code, str(msg)[:120]), code, j)
    except urllib.error.HTTPError as e:
        try:
            e.read()
        except Exception:
            pass
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, e.code, "http_error", "HTTP %s" % e.code, None, None)
    except (socket.timeout, TimeoutError):
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, 0, "timeout", "请求超时（>%ss）" % timeout, None, None)
    except urllib.error.URLError as e:
        ms = (time.perf_counter() - t0) * 1000.0
        if isinstance(e.reason, (socket.timeout, TimeoutError)):
            return (False, ms, 0, "timeout", "请求超时（>%ss）" % timeout, None, None)
        return (False, ms, 0, "conn_error", str(e.reason)[:200], None, None)
    except Exception as e:
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, 0, "other_error", "%s: %s" % (type(e).__name__, str(e)[:160]), None, None)


def do_request(base_url, method, path, token=None, body=None, timeout=REQUEST_TIMEOUT_S):
    """发一次 HTTP 请求并判定成功/失败。返回 (ok, ms, http_status, err_type, detail, biz_code)。"""
    ok, ms, http_status, err_type, detail, biz_code, _payload = do_request_full(
        base_url, method, path, token=token, body=body, timeout=timeout)
    return (ok, ms, http_status, err_type, detail, biz_code)


def login_once(base_url, username, password, timeout=10.0):
    """POST /auth/login 取 data.token；失败抛 PerfError（带明确中文原因）。"""
    url = base_url + "/auth/login"
    data = json.dumps({"username": username, "password": password}).encode("utf-8")
    req = urllib.request.Request(url, data=data, method="POST")
    req.add_header("Content-Type", "application/json")
    try:
        resp = _OPENER.open(req, timeout=timeout)
        raw = resp.read()
    except urllib.error.HTTPError as e:
        try:
            e.read()
        except Exception:
            pass
        raise PerfError("登录失败（账号 %s）：HTTP %s" % (username, e.code))
    except (socket.timeout, TimeoutError):
        raise PerfError("无法连接后端 %s：请求超时（>%ss）。请确认后端已启动且 --base-url 指向后端端口（默认 8080）。"
                        % (base_url, timeout))
    except urllib.error.URLError as e:
        if isinstance(e.reason, (socket.timeout, TimeoutError)):
            raise PerfError("无法连接后端 %s：请求超时（>%ss）。请确认后端已启动且 --base-url 指向后端端口（默认 8080）。"
                            % (base_url, timeout))
        raise PerfError("无法连接后端 %s：%s。请确认后端已启动且 --base-url 指向后端端口（默认 8080），"
                        "不是前端端口 5173/8088/9088。" % (base_url, str(e.reason)[:160]))
    except Exception as e:
        raise PerfError("登录请求异常：%s: %s" % (type(e).__name__, str(e)[:160]))
    try:
        j = json.loads(raw.decode("utf-8"))
    except Exception:
        raise PerfError("后端 %s 返回的不是 JSON——请确认 --base-url 指向后端端口（默认 8080），"
                        "而不是前端端口 5173/8088/9088。" % base_url)
    if not isinstance(j, dict) or j.get("code") != 200:
        raise PerfError("登录失败（账号 %s）：code=%s msg=%s" % (
            username, j.get("code") if isinstance(j, dict) else None, j.get("msg") if isinstance(j, dict) else None))
    data_obj = j.get("data")
    token = data_obj.get("token") if isinstance(data_obj, dict) else None
    if not token:
        raise PerfError("登录响应缺少 data.token（账号 %s）" % username)
    return token


class TokenStore:
    """令牌缓存 + 周期重新登录（线程安全；登录失败保留旧令牌并计数）。"""

    def __init__(self, base_url, accounts, interval):
        self.base_url = base_url
        self.accounts = dict(accounts)
        self.interval = interval
        self.lock = threading.Lock()
        self.tokens = {}
        self.login_count = 0
        self.login_errors = 0
        self.last_error = None

    def preflight(self, names=None):
        """登录账号并缓存令牌；names 缺省=全部 accounts，指定时只登录这些账号。失败抛 PerfError。"""
        targets = list(self.accounts.keys()) if names is None else list(names)
        for name in targets:
            tok = login_once(self.base_url, name, self.accounts[name])
            with self.lock:
                self.tokens[name] = (tok, time.monotonic())
                self.login_count += 1

    def token_for(self, name):
        with self.lock:
            entry = self.tokens.get(name)
            now = time.monotonic()
            if entry and (now - entry[1]) < self.interval:
                return entry[0]
            old = entry[0] if entry else None
            try:
                tok = login_once(self.base_url, name, self.accounts[name])
                self.tokens[name] = (tok, time.monotonic())
                self.login_count += 1
                return tok
            except PerfError as e:
                self.login_errors += 1
                self.last_error = str(e)[:200]
                return old


class Stats:
    """线程安全的请求统计：总量/错误分类/延迟数组/按接口/按分钟段。"""

    def __init__(self, endpoints):
        self.lock = threading.Lock()
        self.total = 0
        self.success = 0
        self.errors = 0
        self.lat = array.array("d")
        self.err_types = {}
        self.http_status = {}
        self.biz_codes = {}
        self.error_samples = []
        self.by_ep = {e["name"]: {"total": 0, "success": 0, "errors": 0, "lat": array.array("d")}
                      for e in endpoints}
        self.segments = {}

    def record(self, ep_name, ok, ms, http_status, err_type, detail, biz_code, minute):
        with self.lock:
            self.total += 1
            ep = self.by_ep[ep_name]
            ep["total"] += 1
            seg = self.segments.get(minute)
            if seg is None:
                seg = {"total": 0, "success": 0, "errors": 0, "lat": array.array("d")}
                self.segments[minute] = seg
            seg["total"] += 1
            if http_status:
                k = str(http_status)
                self.http_status[k] = self.http_status.get(k, 0) + 1
            if ok:
                self.success += 1
                ep["success"] += 1
                seg["success"] += 1
                self.lat.append(ms)
                ep["lat"].append(ms)
                seg["lat"].append(ms)
            else:
                self.errors += 1
                ep["errors"] += 1
                seg["errors"] += 1
                et = err_type or "unknown"
                self.err_types[et] = self.err_types.get(et, 0) + 1
                if et == "biz_code" and biz_code is not None:
                    k = str(biz_code)
                    self.biz_codes[k] = self.biz_codes.get(k, 0) + 1
                sample = "%s: %s" % (et, (detail or "")[:160])
                if len(self.error_samples) < 10 and sample not in self.error_samples:
                    self.error_samples.append(sample)

    def snapshot(self):
        with self.lock:
            return self.total, self.success, self.errors


def resolve_write_readers(base_url, token, count):
    """为 worker 0..count-1 各解析 1 个可借的 perf 读者 id 与用户名（只查 GET /readers，不登录读者账号）。

    选择策略：从 perf_reader_0001 起逐个按 readerNo 精确查（GET /readers?keyword=PR%08d），
    跳过 status != 1 或 borrowedCount >= borrowLimit 的读者——seed_perf M/L 的种子借阅按
    readers 取模生成，同一读者的记录全属在借或全属已还，约 2/10 的 perf 读者被校准成
    borrowedCount≈25 > borrowLimit=5，直接拿去借书会稳定触发额度不足的假错误。
    凑够 count 个可用读者为止；返回 (reader_ids, reader_usernames, err_msg)。
    用户名与 id 一一对应（perf_reader_%04d），供预约→取消子任务登录读者本人令牌。
    """
    reader_ids = []
    reader_usernames = []
    skipped = 0
    candidate = 1
    max_candidate = count * 5 + 50
    while len(reader_ids) < count and candidate <= max_candidate:
        username = PERF_READER_USERNAME % candidate
        reader_no = PERF_READER_NO % candidate
        path = "/readers?keyword=" + reader_no
        ok, _ms, hs, et, detail, _bc, payload = do_request_full(base_url, "GET", path, token=token)
        if not ok:
            return None, None, ("查询 perf 读者 %s 失败（HTTP %s / %s / %s）。--writes 需要 seed_perf.py "
                                "--profile M 或 L 的造数产物，请先对专用库执行造数。" % (username, hs, et, detail))
        data = payload.get("data") if isinstance(payload, dict) else None
        match = None
        if isinstance(data, list):
            for item in data:
                if isinstance(item, dict) and (item.get("username") == username or item.get("readerNo") == reader_no):
                    match = item
                    break
        if match is None:
            return None, None, ("未找到 perf 读者账号 %s（GET /readers?keyword=%s 无匹配）。--writes 需要 "
                                "seed_perf.py --profile M 或 L 造数产物（读者 perf_reader_0001..；S 演示种子不含 "
                                "perf_reader_*），或并发数超过了该数据档的 perf 读者数；请先对专用库执行造数或降低 --concurrency。"
                                % (username, reader_no))
        candidate += 1
        rid = match.get("id")
        try:
            rid = int(rid)
        except (TypeError, ValueError):
            rid = None
        limit = match.get("borrowLimit")
        if not isinstance(limit, int):
            limit = 5
        borrowed = match.get("borrowedCount") or 0
        if rid is None or match.get("status") != 1 or limit <= 0 or borrowed >= limit:
            skipped += 1
            continue
        reader_ids.append(rid)
        reader_usernames.append(username)
    if len(reader_ids) < count:
        return None, None, ("可用 perf 读者不足：需要 %d 个，只找到 %d 个（已跳过 %d 个不可借读者，扫描到 %s）。"
                            "请执行 seed_perf.py --profile M 或 L 重新造数，或降低 --concurrency。"
                            % (count, len(reader_ids), skipped, PERF_READER_USERNAME % (candidate - 1)))
    if skipped:
        print("[预检] 跳过 %d 个不可借的 perf 读者（borrowedCount >= borrowLimit 或状态异常）" % skipped)
    return reader_ids, reader_usernames, None


def resolve_write_books(base_url, token):
    """预取可借的 perf 图书 id 候选池：GET /books?page=1&size=200&keyword=性能测试&onlyStock=true。

    返回 (book_ids, err_msg)；book_ids 仅保留 stock > 0 的记录（借书前必须可借）。
    """
    path = "/books?page=1&size=%d&keyword=%s&onlyStock=true" % (PERF_BOOK_POOL_SIZE, PERF_BOOK_KEYWORD)
    ok, _ms, hs, et, detail, _bc, payload = do_request_full(base_url, "GET", path, token=token)
    if not ok:
        return None, ("查询可借 perf 图书失败（HTTP %s / %s / %s）。--writes 需要 seed_perf.py --profile M 或 L "
                      "的造数产物，请先对专用库执行造数。" % (hs, et, detail))
    data = payload.get("data") if isinstance(payload, dict) else None
    records = data.get("records") if isinstance(data, dict) else None
    book_ids = []
    if isinstance(records, list):
        for item in records:
            if not isinstance(item, dict):
                continue
            bid = item.get("id")
            stock = item.get("stock")
            if isinstance(bid, int) and isinstance(stock, int) and stock > 0:
                book_ids.append(bid)
    if not book_ids:
        return None, ("没有找到可借的 perf 图书（GET /books?keyword=%s&onlyStock=true 返回 0 条 stock>0 记录）。"
                      "--writes 需要 seed_perf.py --profile M 或 L 造数产物（图书名形如「性能测试图书00001」、"
                      "库存 30）；S 演示种子不满足。" % PERF_BOOK_KEYWORD)
    return book_ids, None


def resolve_reserve_books(base_url, token, count):
    """预取预约专用图书 id：GET /books?page=2&size=200&keyword=性能测试&onlyStock=true，取 stock>0 的前 count 本。

    借书书池取 page=1，预约书池取 page=2：BookServiceImpl.page 默认按 id 倒序（orderByDesc(Book::getId)）
    稳定分页，同一过滤条件下两页互不相交；每 worker 固定 1 本（worker idx → reserve_book_pool[idx]）。
    返回 (book_ids, err_msg)；不足 count 本返回预检错误（提示造数或降低并发）。
    """
    path = "/books?page=%d&size=%d&keyword=%s&onlyStock=true" % (
        RESERVE_BOOK_PAGE, PERF_BOOK_POOL_SIZE, PERF_BOOK_KEYWORD)
    ok, _ms, hs, et, detail, _bc, payload = do_request_full(base_url, "GET", path, token=token)
    if not ok:
        return None, ("查询预约书池失败（GET %s → HTTP %s / %s / %s）。--writes 的预约→取消子任务需要 "
                      "seed_perf.py --profile M 或 L 的造数产物，请先对专用库执行造数。"
                      % (path, hs, et, detail))
    data = payload.get("data") if isinstance(payload, dict) else None
    records = data.get("records") if isinstance(data, dict) else None
    book_ids = []
    if isinstance(records, list):
        for item in records:
            if not isinstance(item, dict):
                continue
            bid = item.get("id")
            stock = item.get("stock")
            if isinstance(bid, int) and isinstance(stock, int) and stock > 0:
                book_ids.append(bid)
    if len(book_ids) < count:
        return None, ("预约书池不足：需要 %d 本（每 worker 固定 1 本），GET %s 只找到 %d 本 stock>0 图书。"
                      "请执行 seed_perf.py --profile M 或 L 造数（预约书池取 page=%d），或降低 --concurrency。"
                      % (count, path, len(book_ids), RESERVE_BOOK_PAGE))
    return book_ids[:count], None


def run_write_probe(base_url, tokens, reader_id, book_id):
    """写负载预检：用 librarian01 真实做一次「借书 → 续借 → 还书」（不计入 Stats）。

    - 借书失败 / 借书缺 data.id：直接返回失败（无记录可续借或归还）；
    - 续借失败：不重试，但**仍继续还书**（归还失败同样补偿重试 1 次），最后返回失败并说明续借原因；
    - 还书失败：与负载阶段策略一致补偿重试 1 次，仍失败则返回失败并提示人工归还/重建 perf 库。
    返回 (ok, err_msg)。注意：探针会真实写库 1 条借阅记录（已归还）并产生 BORROW/RENEW/RETURN 操作日志。
    """
    tok = tokens.token_for("librarian01")
    ok, _ms, hs, et, detail, _bc, payload = do_request_full(
        base_url, "POST", "/borrow", token=tok, body={"userId": reader_id, "bookId": book_id})
    if not ok:
        return False, ("写负载探针 POST /borrow 失败（readerId=%s bookId=%s）：HTTP %s / %s / %s"
                       % (reader_id, book_id, hs, et, detail))
    data = payload.get("data") if isinstance(payload, dict) else None
    rec_id = data.get("id") if isinstance(data, dict) else None
    try:
        rec_id = int(rec_id)
    except (TypeError, ValueError):
        rec_id = None
    if rec_id is None:
        return False, ("写负载探针 POST /borrow 返回 code=200 但缺少可用的 data.id（readerId=%s bookId=%s），"
                       "无法继续续借/还书；请检查后端 /borrow 响应结构。" % (reader_id, book_id))

    # 第二步：续借探针（失败不重试，但仍要继续还书，避免借阅记录挂在读者名下）
    nok, _nms, nhs, net, ndetail, _nbc, _np = do_request_full(
        base_url, "POST", "/renew", token=tok, body={"recordId": rec_id})
    renew_err = None
    if not nok:
        renew_err = ("写负载探针 POST /renew 失败（recordId=%s）：HTTP %s / %s / %s"
                     % (rec_id, nhs, net, ndetail))

    # 第三步：还书探针（无论续借成败都要执行）
    rok, _rms, rhs, ret, rdetail, _rbc, _rp = do_request_full(
        base_url, "POST", "/return", token=tok, body={"recordId": rec_id})
    if not rok:
        tok2 = tokens.token_for("librarian01")
        rok2, _rms2, rhs2, ret2, rdetail2, _rbc2, _rp2 = do_request_full(
            base_url, "POST", "/return", token=tok2, body={"recordId": rec_id})
        if not rok2:
            msg = ("写负载探针 POST /return 失败（recordId=%s，补偿重试 1 次仍失败）：首次 HTTP %s / %s / %s；"
                   "重试 HTTP %s / %s / %s。该借阅记录仍为在借状态，请人工归还或重建 perf 库后再跑。"
                   % (rec_id, rhs, ret, rdetail, rhs2, ret2, rdetail2))
            if renew_err:
                msg = renew_err + "；且 " + msg
            return False, msg
        print("[预检] 写负载探针：还书首次失败（%s），补偿重试 1 次成功（recordId=%s）" % (ret, rec_id))
    if renew_err:
        return False, renew_err + "（已继续执行还书，借阅记录已归还，recordId=%s）" % rec_id
    return True, None


def run_write_pair(idx, rng, start_mono, stats, tokens, base_url, reader_ids, book_pool):
    """执行一次「借书→续借→还书」写子任务（权重 12）：「POST /borrow →（借书成功才）POST /renew →（无论续借成败都）POST /return」。

    - 图书：每线程用自己的 rng 从候选池随机挑 1 本可借 perf 图书（200 本池分散并发，避免撞库存）；
    - 读者：worker idx 固定使用 reader_ids[idx]（每 worker 一个，避免撞 borrow_limit=5）；
    - 借书失败（业务码/HTTP/超时等）：按原错误类型计一次 POST /borrow，不发起续借/还书，不编造成功；
    - 借书 code=200 但缺 data.id：记为 write_bad_response，同样不续借不还书；
    - 续借（POST /renew {"recordId": id}，librarian01 代办）：不重试；无论成功或失败都继续还书；
      失败按原错误类型计一次 POST /renew（detail 带 recordId）；
    - 还书首次失败按原错误类型记一次 POST /return，再重试 1 次补偿（重新取令牌）；
      重试成功记一次成功，重试仍失败记为 write_compensation_failed（两次失败均对应真实请求，均计入统计）。
    """
    reader_id = reader_ids[idx]
    book_id = book_pool[rng.randrange(len(book_pool))]
    tok = tokens.token_for("librarian01")
    ok, ms, hs, et, detail, bc, payload = do_request_full(
        base_url, "POST", "/borrow", token=tok, body={"userId": reader_id, "bookId": book_id})
    rec_id = None
    if ok:
        data = payload.get("data") if isinstance(payload, dict) else None
        rec_id = data.get("id") if isinstance(data, dict) else None
        try:
            rec_id = int(rec_id)
        except (TypeError, ValueError):
            rec_id = None
        if rec_id is None:
            ok = False
            et = "write_bad_response"
            detail = "POST /borrow 返回 code=200 但缺少 data.id（readerId=%s bookId=%s）" % (reader_id, book_id)
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    stats.record("POST /borrow", ok, ms, hs, et, detail, bc, minute)
    if not ok:
        return

    # 第二步：续借（librarian01 代办；失败不重试，且无论成败都继续还书）
    nok, nms, nhs, net, ndetail, nbc, _np = do_request_full(
        base_url, "POST", "/renew", token=tok, body={"recordId": rec_id})
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    if nok:
        stats.record("POST /renew", True, nms, nhs, None, None, nbc, minute)
    else:
        ndetail_full = "续借失败（recordId=%s）：%s" % (rec_id, ndetail or "")
        stats.record("POST /renew", False, nms, nhs, net, ndetail_full, nbc, minute)

    # 第三步：还书（无论续借成功或失败都要执行，避免借阅记录/库存泄漏）
    rok, rms, rhs, ret, rdetail, rbc, _rp = do_request_full(
        base_url, "POST", "/return", token=tok, body={"recordId": rec_id})
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    if rok:
        stats.record("POST /return", True, rms, rhs, None, None, rbc, minute)
        return
    # 首次还书失败：按原错误类型记录本次真实请求
    stats.record("POST /return", False, rms, rhs, ret, rdetail, rbc, minute)
    # 有限补偿：重试 1 次还书（重新取令牌，覆盖令牌刚好过期的场景）
    tok2 = tokens.token_for("librarian01")
    rok2, rms2, rhs2, ret2, rdetail2, rbc2, _rp2 = do_request_full(
        base_url, "POST", "/return", token=tok2, body={"recordId": rec_id})
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    if rok2:
        stats.record("POST /return", True, rms2, rhs2, None, None, rbc2, minute)
    else:
        detail2 = "还书补偿重试 1 次仍失败（recordId=%s；首次 %s: %s；重试 %s: %s）" % (
            rec_id, ret, (rdetail or "")[:100], ret2, (rdetail2 or "")[:100])
        stats.record("POST /return", False, rms2, rhs2, "write_compensation_failed", detail2, rbc2, minute)


def run_reserve_probe(base_url, tokens, reader_id, reader_username, book_id):
    """写负载预检：用 worker0 的 perf 读者本人 token 真实做一次「预约 → 取消」（不计入 Stats）。

    - 预约失败 / 预约缺 data.id：直接返回失败（无预约可取消）；
    - 取消失败：与负载阶段策略一致重试 1 次（重新取该读者令牌），仍失败则返回失败并提示
      该预约记录仍为有效状态（含 reservationId，请人工取消或重建 perf 库）。
    返回 (ok, err_msg)。注意：探针会真实写库 1 条预约记录（已取消）并产生 RESERVE/RESERVE_CANCEL
    操作日志与站内通知。
    """
    tok = tokens.token_for(reader_username)
    ok, _ms, hs, et, detail, _bc, payload = do_request_full(
        base_url, "POST", "/reservations", token=tok, body={"bookId": book_id})
    if not ok:
        return False, ("写负载预约探针 POST /reservations 失败（readerId=%s username=%s bookId=%s）："
                       "HTTP %s / %s / %s" % (reader_id, reader_username, book_id, hs, et, detail))
    data = payload.get("data") if isinstance(payload, dict) else None
    res_id = data.get("id") if isinstance(data, dict) else None
    try:
        res_id = int(res_id)
    except (TypeError, ValueError):
        res_id = None
    if res_id is None:
        return False, ("写负载预约探针 POST /reservations 返回 code=200 但缺少可用的 data.id"
                       "（readerId=%s username=%s bookId=%s），无法继续取消；请检查后端 /reservations 响应结构。"
                       % (reader_id, reader_username, book_id))
    path = "/reservations/%d" % res_id
    dok, _dms, dhs, det, ddetail, _dbc, _dp = do_request_full(
        base_url, "DELETE", path, token=tok)
    if not dok:
        tok2 = tokens.token_for(reader_username)
        dok2, _dms2, dhs2, det2, ddetail2, _dbc2, _dp2 = do_request_full(
            base_url, "DELETE", path, token=tok2)
        if not dok2:
            return False, ("写负载预约探针 DELETE %s 失败（reservationId=%s，补偿重试 1 次仍失败）："
                           "首次 HTTP %s / %s / %s；重试 HTTP %s / %s / %s。该预约记录仍为有效状态，"
                           "请人工取消或重建 perf 库后再跑。"
                           % (path, res_id, dhs, det, ddetail, dhs2, det2, ddetail2))
        print("[预检] 写负载预约探针：取消首次失败（%s），补偿重试 1 次成功（reservationId=%s）" % (det, res_id))
    return True, None


def run_reserve_cycle(idx, start_mono, stats, tokens, base_url, reader_ids, reader_usernames, reserve_book_pool):
    """执行一次「预约 → 取消」写子任务（权重 8，读者本人 token）。

    - 读者：worker idx 固定 reader_ids[idx] 与 reader_usernames[idx]（perf_reader_%04d 本人令牌）；
    - 图书：worker idx 固定 reserve_book_pool[idx]（预约书池 page=2，与借书书池 page=1 不相交）；
    - 预约失败（业务码/HTTP/超时等）：按原错误类型计一次 POST /reservations（detail 带 readerId/bookId），
      不取消、不重试；
    - 预约 code=200 但缺 data.id：记为 write_bad_response（计 POST /reservations 错误），不取消；
    - 取消（DELETE /reservations/{id}）首次失败按原错误类型计一次，并重试 1 次补偿（重新取该读者令牌）；
      重试成功记一次成功，重试仍失败记为 write_compensation_failed（两次失败均记在
      DELETE /reservations/{id} 端点下，detail 带 reservationId）。
    """
    reader_id = reader_ids[idx]
    username = reader_usernames[idx]
    book_id = reserve_book_pool[idx]
    tok = tokens.token_for(username)
    ok, ms, hs, et, detail, bc, payload = do_request_full(
        base_url, "POST", "/reservations", token=tok, body={"bookId": book_id})
    res_id = None
    if ok:
        data = payload.get("data") if isinstance(payload, dict) else None
        res_id = data.get("id") if isinstance(data, dict) else None
        try:
            res_id = int(res_id)
        except (TypeError, ValueError):
            res_id = None
        if res_id is None:
            ok = False
            et = "write_bad_response"
            detail = ("POST /reservations 返回 code=200 但缺少 data.id（readerId=%s username=%s bookId=%s）"
                      % (reader_id, username, book_id))
    else:
        detail = "预约失败（readerId=%s bookId=%s）：%s" % (reader_id, book_id, detail or "")
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    stats.record("POST /reservations", ok, ms, hs, et, detail, bc, minute)
    if not ok:
        return

    # 第二步：取消预约（同一读者 token）
    path = "/reservations/%d" % res_id
    dok, dms, dhs, det, ddetail, dbc, _dp = do_request_full(base_url, "DELETE", path, token=tok)
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    if dok:
        stats.record("DELETE /reservations/{id}", True, dms, dhs, None, None, dbc, minute)
        return
    # 首次取消失败：按原错误类型记录本次真实请求（detail 带 reservationId）
    first_detail = "取消预约失败（reservationId=%s）：%s" % (res_id, ddetail or "")
    stats.record("DELETE /reservations/{id}", False, dms, dhs, det, first_detail, dbc, minute)
    # 有限补偿：重试 1 次取消（重新取该读者令牌，覆盖令牌刚好过期的场景）
    tok2 = tokens.token_for(username)
    dok2, dms2, dhs2, det2, ddetail2, dbc2, _dp2 = do_request_full(base_url, "DELETE", path, token=tok2)
    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
    if dok2:
        stats.record("DELETE /reservations/{id}", True, dms2, dhs2, None, None, dbc2, minute)
    else:
        detail2 = "取消预约补偿重试 1 次仍失败（reservationId=%s；首次 %s: %s；重试 %s: %s）" % (
            res_id, det, (ddetail or "")[:100], det2, (ddetail2 or "")[:100])
        stats.record("DELETE /reservations/{id}", False, dms2, dhs2,
                     "write_compensation_failed", detail2, dbc2, minute)


def adapt_markdown_for_writes(md):
    """把 perf_common.render_markdown 里写死的「只读口径」文案替换为写负载口径。

    perf_common.py 不在本任务 Owned 范围，故在 run_perf.py 内对生成的 md 文本做定点替换；
    每条目标不存在时打印警告（不静默失败），避免 perf_common 改版后文案口径不一致。
    """
    pairs = [
        ("- 写操作：未启用（全部为只读接口 + 周期性重新登录）",
         "- 写操作：已启用（读:写 = 80:20；写负载 = 借书→续借→还书（权重 12）+ 预约→取消（权重 8）两种子任务；"
         "借还续账号 librarian01，预约/取消用读者本人 token perf_reader_%04d；周期性重新登录）\n"
         "- 写负载副作用：会产生 operation_log / borrow_record / reservation / notification 写入"
         "（借书→续借→还书后读者在借数回 0，`book.borrow_count` 累计 +1，续借次数=1；"
         "预约→取消写入并取消预约记录、产生 RESERVE/RESERVE_CANCEL 日志与站内通知）；"
         "仅用于专用库（library_db_perf / *_perf），请勿对演示库运行\n"
         "- 写负载预检：1 次真实「借→续借→还」探针 + 1 次「预约→取消」探针"
         "（写入并归还/取消各 1 条记录；不计入负载统计）"),
        ("（认证路径固有行为）；除登录外不调用业务写接口。",
         "（认证路径固有行为；另为每个 worker 登录 perf_reader_%04d 读者账号，预约/取消用读者本人 token）；"
         "按权重混入 借书→续借→还书（权重 12）+ 预约→取消（权重 8）写负载（读:写 = 80:20）。"),
        ("预检（登录与各接口探活）不计入负载统计；",
         "预检（登录、各接口探活与写负载 借→续借→还 / 预约→取消 探针）不计入负载统计；"),
        ("本版本未实现写负载与 firstscreen（首屏 FCP/LCP）。",
         "firstscreen（首屏 FCP/LCP）尚未实现。"),
    ]
    for old, new in pairs:
        if old not in md:
            print("[警告] summary.md 写负载文案适配未命中：%r" % old[:48])
            continue
        md = md.replace(old, new, 1)
    return md


def print_plan(args, base_url, duration_s, concurrency, out_dir, data_profile_desc):
    print("=" * 72)
    print("[dry-run] run_perf 负载计划（不发起任何网络请求、不访问数据库、不写文件）")
    print("=" * 72)
    print("profile      : %s" % args.profile)
    print("base-url     : %s（应为后端端口；不要用前端端口 5173/8088/9088）" % base_url)
    print("并发         : %d" % concurrency)
    print("时长         : %s（%.1fs）" % (args.duration or PROFILE_DEFAULTS[args.profile]["duration"], duration_s))
    if args.writes:
        print("写操作       : 启用（读:写 = 80:20（8:2）；写负载 = 借书→续借→还书（权重 12）+ 预约→取消（权重 8）两种子任务；"
              "借还续账号 librarian01，预约/取消用读者本人 token perf_reader_%04d）")
        print("写负载数据   : 需要 seed_perf.py --profile M/L 造数产物（perf_reader_0001.. 读者 + 书名含「性能测试」且 stock>0 的图书；"
              "借书书池 page=1、预约书池 page=2 不相交）")
        print("写负载副作用 : 会写 operation_log / borrow_record / reservation / notification"
              "（借书→续借→还书后读者在借数回 0，book.borrow_count 累计 +1，续借次数=1；"
              "预约→取消写入并取消预约记录、产生 RESERVE/RESERVE_CANCEL 日志与站内通知）；"
              "仅用于专用库 library_db_perf / *_perf，请勿对演示库运行")
        print("写负载预检   : 运行时先做 1 次真实「借→续借→还」探针 + 1 次「预约→取消」探针（不计入负载统计；"
              "会多 1 条已归还借阅记录、1 条已取消预约记录及相关 BORROW/RENEW/RETURN/RESERVE/RESERVE_CANCEL 日志与站内通知）")
    else:
        print("写操作       : 无（全部只读接口；仅登录取令牌）")
    print("周期重新登录 : 每 %.0fs（账号：%s）" % (args.relogin_interval, ", ".join(sorted(ACCOUNTS))))
    print("随机种子     : %s" % args.seed)
    print("环境描述     : %s" % (args.env_desc or "（未填写）"))
    print("数据档       : %s" % data_profile_desc)
    print("输出目录     : %s" % out_dir)
    if args.writes:
        print("接口计划（读:写 = 80:20，权重合计 100；读接口 24/12/20/12/12 合计 80 + 写任务 借→续借→还 权重 12、"
              "预约→取消 权重 8（合计 20）；5 个写端点展示权重各 4 合计 20 仅用于报告展示）：")
        for e in endpoints_for(True):
            if e.get("write"):
                if e["name"] in ("POST /borrow", "POST /renew", "POST /return"):
                    note = "写负载·借→续借→还（任务权重 12）：POST /borrow 成功才 POST /renew，无论续借成败都 POST /return"
                else:
                    note = "写负载·预约→取消（任务权重 8）：读者本人 token，POST /reservations 成功才 DELETE /reservations/{id}"
                print("  [权重 %2d] %-6s %-24s 账号=%-14s （%s）" % (
                    e["weight"], e["method"], e["path"], e["account"], note))
            else:
                print("  [权重 %2d] %-4s %s  账号=%s" % (e["weight"], e["method"], e["path"], e["account"]))
        if args.data_profile == "S":
            print("[警告] --writes 需要 seed_perf.py --profile M/L 造数产物；S 演示种子不含 perf_reader_* 与"
                  "「性能测试」图书，运行时预检会失败。")
    else:
        print("接口计划（权重合计 100）：")
        for e in ENDPOINTS:
            print("  [权重 %2d] %-4s %s  账号=%s" % (e["weight"], e["method"], e["path"], e["account"]))
    print("=" * 72)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="LibMS 统一性能压测 runner（默认只读负载；--writes 可混入 借书→续借→还书（权重 12）+ "
                    "预约→取消（权重 8）两种写子任务；light / medium / soak；firstscreen 尚未实现）。",
        epilog="示例：python test/perf/run_perf.py --profile soak --duration 30m "
               "--env-desc \"2C2G (Docker 限额模拟)\"。"
               "默认时长：light=30s、medium=60s、soak=30m；默认并发：light=8、medium=40、soak=20。"
               "默认只发只读 GET 请求 + 登录，不调用借书/续借/还书等写接口；"
               "登录成功会由后端写一条 LOGIN 审计日志。firstscreen（首屏 FCP/LCP）尚未实现。"
               "--writes 默认关，仅用于专用 perf 库（library_db_perf / *_perf），会写 operation_log/borrow_record/reservation/notification。")
    parser.add_argument("--profile", choices=["light", "medium", "soak", "firstscreen"], default="light",
                        help="负载档：light（默认，30s/8 并发）、medium（60s/40 并发）、soak（30m/20 并发）、"
                             "firstscreen（尚未实现，不产出数字）")
    parser.add_argument("--base-url", default=DEFAULT_BASE_URL,
                        help="后端地址（默认 %s；不要用前端端口 5173/8088/9088）" % DEFAULT_BASE_URL)
    parser.add_argument("--duration", default=None,
                        help="持续时长（如 30s / 5m / 1h；默认 light=30s、medium=60s、soak=30m）")
    parser.add_argument("--concurrency", type=int, default=None,
                        help="并发线程数（默认 light=8、medium=40、soak=20）")
    parser.add_argument("--env-desc", default="", help="环境描述（写入报告），如 \"2C2G (Docker 限额模拟)\"")
    parser.add_argument("--out", default=None,
                        help="输出目录（默认 <项目根>/test/artifacts/perf_<YYYYMMDD_HHMMSS>/）")
    parser.add_argument("--data-profile", type=str.upper, choices=["S", "M", "L"], default=None,
                        help="声明数据档（仅写入报告，不校验数据库）：S=docs/04 种子；M/L=seed_perf.py 造数")
    parser.add_argument("--seed", type=int, default=DEFAULT_SEED, help="随机种子（默认 %d）" % DEFAULT_SEED)
    parser.add_argument("--relogin-interval", type=float, default=DEFAULT_RELOGIN_INTERVAL_S,
                        help="周期重新登录间隔秒数（默认 %.0f）" % DEFAULT_RELOGIN_INTERVAL_S)
    parser.add_argument("--writes", action="store_true",
                        help="启用写负载（默认关）：按权重混入两种写子任务（读:写 = 80:20，写总权重 20）："
                             "A 借书→续借→还书（权重 12，librarian01：POST /borrow 成功才 POST /renew，"
                             "无论续借成败都 POST /return）；B 预约→取消（权重 8，读者本人 token "
                             "perf_reader_%%04d：POST /reservations 成功才 DELETE /reservations/{id}）；"
                             "需 seed_perf.py --profile M/L 造数产物（perf 读者 + 书名含「性能测试」的可借图书，"
                             "借书书池 page=1、预约书池 page=2 不相交）；"
                             "会写 operation_log/borrow_record/reservation/notification，"
                             "仅用于专用库（library_db_perf / *_perf），请勿对演示库运行")
    parser.add_argument("--dry-run", action="store_true",
                        help="只打印负载计划（URL/并发/时长/输出路径）后退出 0，不联网/不写文件")
    args = parser.parse_args(argv)

    if args.profile == "firstscreen":
        print("[未实现] firstscreen（首屏 FCP/LCP 测速）尚未实现：本版本未提供 test/perf/firstscreen.js，"
              "也不产出占位数字。")
        print("           首屏测速需在生产构建 + 浏览器环境执行（见 docs/22_性能口径与压测指南.md §5 与 "
              "test/perf/README.md）。")
        return 2

    base_url = (args.base_url or "").strip().rstrip("/")
    if not (base_url.startswith("http://") or base_url.startswith("https://")):
        print("[ERROR] --base-url 必须以 http:// 或 https:// 开头：%r" % args.base_url)
        return 2
    parsed = urllib.parse.urlparse(base_url)
    try:
        port = parsed.port
    except ValueError:
        print("[ERROR] --base-url 端口非法：%r" % args.base_url)
        return 2
    if port in FRONTEND_PORTS:
        print("[警告] --base-url 端口 %s 通常是前端端口（5173/8088/9088）；run_perf 需要后端地址（默认 8080）。"
              % port)

    defaults = PROFILE_DEFAULTS[args.profile]
    dur_arg = args.duration or defaults["duration"]
    try:
        duration_s = PC.parse_duration(dur_arg)
    except ValueError as e:
        print("[ERROR] --duration 无效：%s" % e)
        return 2
    concurrency = args.concurrency if args.concurrency is not None else defaults["concurrency"]
    if concurrency < 1:
        print("[ERROR] --concurrency 必须 >= 1")
        return 2
    if args.relogin_interval <= 0:
        print("[ERROR] --relogin-interval 必须 > 0")
        return 2

    root = PC.find_project_root()
    stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    out_dir = os.path.abspath(args.out) if args.out else os.path.join(root, "test", "artifacts", "perf_" + stamp)
    data_profile_desc = DATA_PROFILE_DESC.get(args.data_profile, UNSPECIFIED_DATA_DESC) if args.data_profile \
        else UNSPECIFIED_DATA_DESC

    if args.dry_run:
        print_plan(args, base_url, duration_s, concurrency, out_dir, data_profile_desc)
        return 0

    writes_enabled = bool(args.writes)

    try:
        # 预检：登录（快速失败，给出明确中文错误）
        tokens = TokenStore(base_url, ACCOUNTS, args.relogin_interval)
        tokens.preflight()
        print("[预检] 后端可达：%s；登录成功：%s" % (base_url, ", ".join(sorted(ACCOUNTS))))
        # 预检：各接口探活（不计入统计），避免带错路径/权限跑完整个时长
        for e in ENDPOINTS:
            tok = tokens.token_for(e["account"])
            ok, _ms, hs, et, detail, _bc = do_request(base_url, e["method"], e["path"], token=tok)
            if not ok:
                print("[预检失败] %s → HTTP %s / %s / %s" % (e["name"], hs, et, detail))
                print("请确认后端已按该账号角色启动、接口路径正确、数据档已准备"
                      "（S=docs/04 种子；M/L=seed_perf.py）。")
                return 2
        print("[预检] %d 个只读接口探活通过（预检请求不计入负载统计）" % len(ENDPOINTS))

        # 写负载预检（--writes）：perf 读者（含读者本人登录）+ 借书书池(page=1) + 预约书池(page=2，不相交)
        # + 一次真实「借→续借→还」探针 + 一次真实「预约→取消」探针（均不计入 Stats）
        write_reader_ids, write_reader_usernames = [], []
        write_book_pool, write_reserve_book_pool = [], []
        if writes_enabled:
            tok_lib = tokens.token_for("librarian01")
            write_reader_ids, write_reader_usernames, err = resolve_write_readers(base_url, tok_lib, concurrency)
            if err:
                print("[预检失败] %s" % err)
                return 2
            # 预约→取消子任务需要读者本人令牌：把每个 worker 对应的 perf 读者登记进 TokenStore 并预检登录
            for uname in write_reader_usernames:
                tokens.accounts[uname] = PERF_READER_PASSWORD
            try:
                tokens.preflight(write_reader_usernames)
            except PerfError as e:
                print("[预检失败] perf 读者登录失败：%s。--writes 的预约→取消子任务需要读者本人令牌，"
                      "请确认 perf 读者账号存在且口令为 %s（seed_perf.py --profile M/L 造数）。"
                      % (e, PERF_READER_PASSWORD))
                return 2
            write_book_pool, err = resolve_write_books(base_url, tok_lib)
            if err:
                print("[预检失败] %s" % err)
                return 2
            write_reserve_book_pool, err = resolve_reserve_books(base_url, tok_lib, concurrency)
            if err:
                print("[预检失败] %s" % err)
                return 2
            overlap = sorted(set(write_book_pool) & set(write_reserve_book_pool))
            if overlap:
                print("[预检失败] 借书书池（page=1）与预约书池（page=2）存在交集 %s：预约中的书被预约读者占用会"
                      "阻塞借书任务；请检查后端图书分页排序是否稳定（默认按 id 倒序）或降低 --concurrency 后重试。"
                      % overlap[:10])
                return 2
            probe_ok, probe_err = run_write_probe(base_url, tokens, write_reader_ids[0], write_book_pool[0])
            if not probe_ok:
                print("[预检失败] %s" % probe_err)
                return 2
            rprobe_ok, rprobe_err = run_reserve_probe(
                base_url, tokens, write_reader_ids[0], write_reader_usernames[0], write_reserve_book_pool[0])
            if not rprobe_ok:
                print("[预检失败] %s" % rprobe_err)
                return 2
            print("[预检] 写负载就绪：%d 个可借 perf 读者（每 worker 固定 1 个，对应 %d 并发；均已登录读者本人令牌）、"
                  "%d 本可借 perf 图书（借书书池 page=1）、%d 本预约专用图书（预约书池 page=2，与借书书池不相交）；"
                  "借→续借→还探针通过（会写库，仅专用库；真实写入并归还 1 条借阅记录，产生 BORROW/RENEW/RETURN "
                  "操作日志各 1 条；探针不计入负载统计）；预约→取消探针通过（会写库，仅专用库；真实写入并取消 1 条"
                  "预约记录，产生 RESERVE/RESERVE_CANCEL 操作日志各 1 条及站内通知；探针不计入负载统计）"
                  % (len(write_reader_ids), concurrency, len(write_book_pool), len(write_reserve_book_pool)))

        env = PC.collect_env(args.env_desc)
        os.makedirs(out_dir, exist_ok=True)
        gitignore = os.path.join(out_dir, ".gitignore")
        if not os.path.exists(gitignore):
            with open(gitignore, "w", encoding="utf-8") as f:
                f.write("*\n")

        if writes_enabled:
            print("[警告] --writes 已启用：读:写 = 80:20，写负载 = 借书→续借→还书（权重 12）+ 预约→取消（权重 8）"
                  "两种子任务；将写入 operation_log / borrow_record / reservation / notification"
                  "（仅限专用 perf 库，请勿对演示库运行）")
        print("=" * 72)
        print("LibMS 性能压测：profile=%s 并发=%d 时长=%.0fs 后端=%s" % (
            args.profile, concurrency, duration_s, base_url))
        print("输出目录：%s" % out_dir)
        print("=" * 72)

        tasks, endpoints = build_tasks(writes_enabled)
        stats = Stats(endpoints)
        cum = []
        acc = 0
        for t in tasks:
            acc += t["weight"]
            cum.append(acc)
        start_wall = datetime.datetime.now().astimezone()
        start_mono = time.monotonic()
        deadline = start_mono + duration_s

        def worker(idx):
            rng = random.Random(args.seed + idx)
            while True:
                if time.monotonic() >= deadline:
                    break
                pick = bisect.bisect_right(cum, rng.random() * acc)
                task = tasks[min(pick, len(tasks) - 1)]
                if task["kind"] == "read":
                    ep = task["endpoint"]
                    tok = tokens.token_for(ep["account"])
                    ok, ms, hs, et, detail, bc = do_request(base_url, ep["method"], ep["path"], token=tok)
                    minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
                    stats.record(ep["name"], ok, ms, hs, et, detail, bc, minute)
                elif task["kind"] == "write_borrow_cycle":
                    run_write_pair(idx, rng, start_mono, stats, tokens, base_url,
                                   write_reader_ids, write_book_pool)
                else:
                    run_reserve_cycle(idx, start_mono, stats, tokens, base_url,
                                      write_reader_ids, write_reader_usernames,
                                      write_reserve_book_pool)

        threads = [threading.Thread(target=worker, args=(i,), daemon=True) for i in range(concurrency)]
        for t in threads:
            t.start()
        progress_every = 10.0 if duration_s <= 120 else 30.0
        last_report = start_mono
        while any(t.is_alive() for t in threads):
            now = time.monotonic()
            if now - last_report >= progress_every:
                tot, suc, err = stats.snapshot()
                elapsed = now - start_mono
                print("[进度] %.1fs/%.1fs 请求 %d 成功 %d 错误 %d 吞吐 %.1f/s" % (
                    elapsed, duration_s, tot, suc, err, (suc / elapsed) if elapsed > 0 else 0.0), flush=True)
                last_report = now
            time.sleep(0.2)
        for t in threads:
            t.join()
        end_mono = time.monotonic()
        end_wall = datetime.datetime.now().astimezone()
        duration_actual = max(0.0, end_mono - start_mono)

        login_info = {"count": tokens.login_count, "errors": tokens.login_errors,
                      "last_error": tokens.last_error}
        result = PC.build_result(stats, endpoints, duration_actual, login_info)
        if writes_enabled:
            notes = [
                "只记录本次运行的实际观测值，不是任意环境的性能承诺；口径见 docs/22_性能口径与压测指南.md",
                "延迟分位数仅统计成功请求（HTTP 2xx 且 JSON code==200），最近秩法",
                "读接口 + 两种写子任务（读:写 = 80:20 按任务选择权重）：A 借书→续借→还书（权重 12，POST /borrow → "
                "成功后 POST /renew → 无论续借成败都 POST /return；借书失败不续借不还书；续借失败不重试且仍继续还书；"
                "还书失败重试 1 次补偿，仍失败记 write_compensation_failed）；B 预约→取消（权重 8，读者本人 token "
                "POST /reservations → 成功后 DELETE /reservations/{id}；预约失败不取消不重试；取消失败重试 1 次补偿，"
                "仍失败记 write_compensation_failed）",
                "写负载仅用于专用库（library_db_perf / *_perf），会产生 operation_log / borrow_record / reservation / "
                "notification 写入（借书→续借→还书后读者在借数回 0，book.borrow_count 累计 +1，续借次数=1；"
                "预约→取消写入并取消预约记录、产生 RESERVE/RESERVE_CANCEL 日志与站内通知），请勿对演示库运行",
                "写负载预检含 1 次真实「借→续借→还」探针与 1 次「预约→取消」探针（各写入并归还/取消 1 条记录；不计入负载统计）",
                "firstscreen（首屏 FCP/LCP）尚未实现，本报告不含首屏数字",
            ]
        else:
            notes = [
                "只记录本次运行的实际观测值，不是任意环境的性能承诺；口径见 docs/22_性能口径与压测指南.md",
                "延迟分位数仅统计成功请求（HTTP 2xx 且 JSON code==200），最近秩法",
                "全部为只读接口 + 周期性重新登录；不调用业务写接口",
                "firstscreen（首屏 FCP/LCP）尚未实现，本报告不含首屏数字",
            ]
        report = {
            "tool": "run_perf.py",
            "version": TOOL_VERSION,
            "profile": args.profile,
            "generated_at": end_wall.isoformat(timespec="seconds"),
            "started_at": start_wall.isoformat(timespec="seconds"),
            "finished_at": end_wall.isoformat(timespec="seconds"),
            "env": env,
            "params": {
                "profile": args.profile,
                "base_url": base_url,
                "duration_arg": dur_arg,
                "duration_target_s": round(duration_s, 3),
                "duration_actual_s": round(duration_actual, 3),
                "concurrency": concurrency,
                "seed": args.seed,
                "env_desc": args.env_desc,
                "data_profile": args.data_profile or "unspecified",
                "data_profile_desc": data_profile_desc,
                "relogin_interval_s": args.relogin_interval,
                "writes_enabled": writes_enabled,
                "accounts": sorted(ACCOUNTS.keys()),
                "endpoints": [dict(e) for e in endpoints],
            },
            "result": result,
            "notes": notes,
        }
        if writes_enabled:
            report["params"].update({
                "write_ratio": "80:20（读:写，按任务选择权重；读接口 24/12/20/12/12 合计 80 + 写子任务 "
                               "借→续借→还 12 + 预约→取消 8 = 20）",
                "write_mode": "两种写子任务：A 借书→续借→还书（权重 12，librarian01 代办：POST /borrow 成功并拿到 data.id "
                              "才 POST /renew；无论续借成功或失败都继续 POST /return；借书失败不续借不还书；续借失败不重试"
                              "并计 POST /renew 错误；还书失败重试 1 次补偿，仍失败记 write_compensation_failed）；"
                              "B 预约→取消（权重 8，读者本人 token perf_reader_%04d：POST /reservations 成功并拿到 data.id "
                              "才 DELETE /reservations/{id}；预约失败不取消不重试；取消失败重试 1 次补偿，仍失败记 "
                              "write_compensation_failed）",
                "write_steps": ["POST /borrow", "POST /renew", "POST /return",
                                "POST /reservations", "DELETE /reservations/{id}"],
                "write_pair_weight": WRITE_PAIR_WEIGHT,
                "write_borrow_cycle_weight": WRITE_BORROW_CYCLE_WEIGHT,
                "write_reserve_cycle_weight": WRITE_RESERVE_CYCLE_WEIGHT,
                "write_account": "librarian01",
                "write_reserve_account": "perf_reader_%04d（读者本人 token）",
                "write_reader_count": len(write_reader_ids),
                "write_reader_accounts_count": len(write_reader_usernames),
                "write_reader_accounts": list(write_reader_usernames),
                "write_book_pool_size": len(write_book_pool),
                "write_reserve_book_pool_size": len(write_reserve_book_pool),
                "write_preflight_probe": True,
                "write_reserve_preflight_probe": True,
            })
        json_path = os.path.join(out_dir, "summary.json")
        md_path = os.path.join(out_dir, "summary.md")
        with open(json_path, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
            f.write("\n")
        md_text = PC.render_markdown(report)
        if writes_enabled:
            md_text = adapt_markdown_for_writes(md_text)
        with open(md_path, "w", encoding="utf-8") as f:
            f.write(md_text)

        lm = result["latency_ms"]
        print("-" * 72)
        print("总请求 %d  成功 %d  错误 %d（%.4f%%）  吞吐 %.2f req/s" % (
            result["total"], result["success"], result["errors"],
            result["error_rate"] * 100.0, result["throughput_rps"]))
        print("延迟（ms，仅成功）：p50 %.2f  p95 %.2f  p99 %.2f  平均 %.2f  最大 %.2f" % (
            lm["p50_ms"], lm["p95_ms"], lm["p99_ms"], lm["avg_ms"], lm["max_ms"]))
        if result["drift"]:
            d = result["drift"]
            print("漂移（后段 vs 前段）：p95 %+.2f ms  平均 %+.2f ms  吞吐 %+.2f req/s" % (
                d["p95_delta_ms"], d["avg_delta_ms"], d["throughput_delta_rps"]))
        if writes_enabled:
            wb = result["by_endpoint"].get("POST /borrow", {})
            wn = result["by_endpoint"].get("POST /renew", {})
            wr = result["by_endpoint"].get("POST /return", {})
            wres = result["by_endpoint"].get("POST /reservations", {})
            wcan = result["by_endpoint"].get("DELETE /reservations/{id}", {})
            print("写负载：借书→续借→还书（权重 12）POST /borrow 成功 %d/%d；POST /renew 成功 %d/%d；"
                  "POST /return 成功 %d/%d；预约→取消（权重 8）POST /reservations 成功 %d/%d；"
                  "DELETE /reservations/{id} 成功 %d/%d（含补偿重试；读:写 = 80:20；仅专用 perf 库）" % (
                      wb.get("success", 0), wb.get("total", 0),
                      wn.get("success", 0), wn.get("total", 0),
                      wr.get("success", 0), wr.get("total", 0),
                      wres.get("success", 0), wres.get("total", 0),
                      wcan.get("success", 0), wcan.get("total", 0)))
        print("报告：%s" % md_path)
        print("数据：%s" % json_path)
        return 0
    except PerfError as e:
        print("[ERROR] %s" % e)
        return 2
    except KeyboardInterrupt:
        print("\n[中断] 用户中断压测（未生成报告）")
        return 130


if __name__ == "__main__":
    sys.exit(main())

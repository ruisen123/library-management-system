# -*- coding: utf-8 -*-
"""LibMS 统一性能压测 runner（test/perf/run_perf.py）。

用途：按 docs/22_性能口径与压测指南.md 的口径，对运行中的 LibMS 后端发起持续并发负载
      （默认只读接口；加 --writes 后按权重混入两种写子任务：借书→续借→还书 权重 12 +
      预约→取消 权重 8，读:写 = 80:20；加 --writes-fines 后按权重混入罚金/赔偿写子任务 C：
      借书→赔偿登记→罚金缴款→补回库存 权重 20，读:写 = 80:20；--writes 与 --writes-fines 互斥），
      输出环境指纹 + 吞吐/错误率/延迟分位数（p50/p95/p99）+ soak 分段漂移，
      生成 summary.json 与 summary.md。

用法示例：
  python test/perf/run_perf.py --profile light --env-desc "2C4G 本机"
  python test/perf/run_perf.py --profile medium --concurrency 40 --duration 60s
  python test/perf/run_perf.py --profile soak --duration 30m --env-desc "2C2G (Docker 限额模拟)"
  python test/perf/run_perf.py --profile light --dry-run    # 只看计划，不联网/不写文件
  python test/perf/run_perf.py --profile light --dry-run --writes    # 查看写负载计划（不联网）
  python test/perf/run_perf.py --profile light --writes --data-profile M    # 混入借还续 + 预约取消写负载
  python test/perf/run_perf.py --profile light --writes-fines --data-profile M  # 混入罚金/赔偿写负载

前置：
  1. 后端已启动（默认 --base-url http://127.0.0.1:8080；不要用前端端口 5173/8088/9088）
  2. 数据档：S=docs/04 种子；M/L 先跑 test/perf/seed_perf.py --profile M|L 造数
  3. 账号 admin / librarian01（口令 123456，与 docs/04 种子一致；如改过口令请改本脚本 ACCOUNTS）
  4. --writes 需要 seed_perf.py --profile M/L 的产物（perf_reader_0001.. 读者 + 书名含「性能测试」的可借图书；
     预约/取消用 perf_reader_* 读者本人令牌，口令同为 123456；借书书池 page=1、预约书池 page=2 不相交）
  5. --writes-fines 同样需要 seed_perf.py --profile M/L 的产物：perf 读者（librarian01 代办，不登录读者令牌）、
     赔偿专用书池取 page=3（每 worker 独占 1 本，与借书池 page=1、预约池 page=2 不相交）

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
  - 可选 --writes-fines（默认关；与 --writes 互斥）：读接口权重同样缩放到 80（24/12/20/12/12），
    写负载为子任务 C「借书→赔偿登记→罚金缴款→补回库存」权重 20（全部请求用 librarian01 令牌）；
    每轮先结算该读者名下残留未缴罚金，再借书→POST /fines/compensate（破损赔偿 1.00 元）→
    GET /fines 定位 borrowId 匹配的罚金 id→PUT /fines/{id}/pay→GET /books/{id} 取详情→
    PUT /books/{id} 将 totalStock 与 stock 同 +1 补回库存（账目守恒，可无限循环；
    每轮新增 1 条 COMPENSATED 借阅、1 条已缴罚金、1 条 FINE_UNPAID 通知及若干操作日志）；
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

# —— 罚金/赔偿写负载（--writes-fines，默认关；与 --writes 互斥）：读:写 = 80:20 ——
# 读接口权重同样缩放到 80（24/12/20/12/12）；写负载为子任务 C「借书→赔偿登记→罚金缴款→补回库存」权重 20
# （不会单独选中某个写接口）；4 个写端点展示权重各 5（合计 20），2 个辅助只读端点（GET /fines 查询、
# GET /books/{id} 详情）展示权重 0，仅用于 by_endpoint/summary.md 展示，辅助端点不参与任务选择。
FINES_CYCLE_WEIGHT = 20
FINES_BOOK_PAGE = 3
FINES_FINE_AMOUNT = 1.0
FINES_FINE_TYPE = 2
FINES_FINE_REMARK = "性能测试赔偿"
FINES_FINE_STATUS_UNPAID = 1
FINES_FINE_PAGE_SIZE = 50
FINES_EP_BORROW = "POST /borrow"
FINES_EP_COMPENSATE = "POST /fines/compensate"
FINES_EP_PAY = "PUT /fines/{id}/pay"
FINES_EP_BOOK_UPDATE = "PUT /books/{id}"
FINES_AUX_GET_FINES = "GET /fines?page=1&size=50&status=1&userId={id}"
FINES_AUX_GET_BOOK = "GET /books/{id}"
FINES_WRITE_ENDPOINTS = [
    {"name": FINES_EP_BORROW, "method": "POST", "path": "/borrow", "account": "librarian01",
     "weight": 5, "write": True},
    {"name": FINES_EP_COMPENSATE, "method": "POST", "path": "/fines/compensate", "account": "librarian01",
     "weight": 5, "write": True},
    {"name": FINES_EP_PAY, "method": "PUT", "path": "/fines/{id}/pay", "account": "librarian01",
     "weight": 5, "write": True},
    {"name": FINES_EP_BOOK_UPDATE, "method": "PUT", "path": "/books/{id}", "account": "librarian01",
     "weight": 5, "write": True},
]
FINES_AUX_ENDPOINTS = [
    {"name": FINES_AUX_GET_FINES, "method": "GET",
     "path": "/fines?page=1&size=50&status=1&userId={id}", "account": "librarian01",
     "weight": 0, "auxiliary": True},
    {"name": FINES_AUX_GET_BOOK, "method": "GET", "path": "/books/{id}", "account": "librarian01",
     "weight": 0, "auxiliary": True},
]


def endpoints_for(writes_enabled, writes_fines_enabled=False):
    """返回本次运行的接口清单。

    - 只读模式：返回原 ENDPOINTS 的副本（字段、顺序、权重与旧版完全一致，不新增字段；调用方修改不污染全局）；
    - 写模式：读接口权重按 80/100 等比缩放（24/12/20/12/12）+ 五个写接口
      （POST /borrow、POST /renew、POST /return、POST /reservations、DELETE /reservations/{id}，
      weight 各 4 合计 20，write=True；仅展示权重）。
    - 罚金/赔偿写模式（writes_fines_enabled）：读接口同样缩放为 24/12/20/12/12 + 四个写端点
      （POST /borrow、POST /fines/compensate、PUT /fines/{id}/pay、PUT /books/{id}，weight 各 5 合计 20，
      write=True）+ 两个辅助只读端点（GET /fines?page=1&size=50&status=1&userId={id}、GET /books/{id}，
      weight 0，auxiliary=True，仅计入统计不参与任务选择）。
    """
    if writes_fines_enabled:
        endpoints = []
        for e in ENDPOINTS:
            d = dict(e)
            d["weight"] = int(round(e["weight"] * READ_WEIGHT_WRITES / 100.0))
            endpoints.append(d)
        endpoints.extend(dict(w) for w in FINES_WRITE_ENDPOINTS)
        endpoints.extend(dict(a) for a in FINES_AUX_ENDPOINTS)
        return endpoints
    if not writes_enabled:
        return [dict(e) for e in ENDPOINTS]
    endpoints = []
    for e in ENDPOINTS:
        d = dict(e)
        d["weight"] = int(round(e["weight"] * READ_WEIGHT_WRITES / 100.0))
        endpoints.append(d)
    endpoints.extend(dict(w) for w in WRITE_ENDPOINTS)
    return endpoints


def build_tasks(writes_enabled, writes_fines_enabled=False):
    """返回 (tasks, endpoints)：tasks 是加权随机选择的单元，endpoints 是报告用的接口清单。

    - 只读模式：tasks = 5 个读接口任务（权重 30/15/25/15/15，与旧版逐项一致）；
    - 写模式：tasks = 5 个读接口任务（权重 80 等比缩放：24/12/20/12/12，合计 80）
      + 两种写子任务（合计 20）：write_borrow_cycle 权重 12（借书→续借→还书）+
      write_reserve_cycle 权重 8（预约→取消）。
    - 罚金/赔偿写模式：tasks = 5 个读接口任务（权重 24/12/20/12/12，合计 80）+ 一种写子任务
      write_fines_cycle 权重 20（借书→赔偿登记→罚金缴款→补回库存）；辅助端点（weight 0）不参与任务选择。
    """
    if writes_fines_enabled:
        endpoints = endpoints_for(False, True)
        tasks = [{"kind": "read", "endpoint": e, "weight": e["weight"]}
                 for e in endpoints if not e.get("write") and not e.get("auxiliary")]
        tasks.append({"kind": "write_fines_cycle", "weight": FINES_CYCLE_WEIGHT})
        return tasks, endpoints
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


def _perf_minute(start_mono):
    return int(max(0.0, time.monotonic() - start_mono) // 60.0)


def fetch_perf_book_page_ids(base_url, token, page):
    """拉取指定页的 perf 可借图书 id 列表（GET /books?page=<page>&size=200&keyword=性能测试&onlyStock=true）。

    返回 (book_ids, err_msg)；book_ids 仅保留 stock > 0 的记录。用于 --writes-fines 的赔偿专用书池（page=3）
    与三池互不相交校验（page=1 / page=2 仅用于校验，不参与负载）。
    """
    path = "/books?page=%d&size=%d&keyword=%s&onlyStock=true" % (page, PERF_BOOK_POOL_SIZE, PERF_BOOK_KEYWORD)
    ok, _ms, hs, et, detail, _bc, payload = do_request_full(base_url, "GET", path, token=token)
    if not ok:
        return None, "查询 perf 图书书池失败（GET %s → HTTP %s / %s / %s）" % (path, hs, et, detail)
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
    return book_ids, None


def resolve_fines_books(base_url, token, count):
    """预取赔偿专用书池：GET /books?page=3&size=200&keyword=性能测试&onlyStock=true，取 stock>0 的前 count 本。

    借书池 page=1、预约池 page=2、赔偿池 page=3：BookServiceImpl.page 默认按 id 倒序
    （orderByDesc(Book::getId)）稳定分页，同一过滤条件下三页互不相交（预检仍会校验）；
    每 worker 独占 1 本（worker idx → fines_book_pool[idx]），避免并发互相覆盖 book.stock/totalStock。
    返回 (book_ids, err_msg)；不足 count 本返回预检错误（提示造数或降低并发）。
    """
    ids, err = fetch_perf_book_page_ids(base_url, token, FINES_BOOK_PAGE)
    if err:
        return None, (err + "。--writes-fines 的罚金/赔偿写子任务需要 seed_perf.py --profile M 或 L 的造数产物，"
                      "请先对专用库执行造数。")
    if len(ids) < count:
        return None, ("赔偿专用书池不足：需要 %d 本（每 worker 独占 1 本），GET /books?page=%d&size=%d&keyword=%s"
                      "&onlyStock=true 只找到 %d 本 stock>0 图书。请执行 seed_perf.py --profile M 或 L 造数"
                      "（赔偿书池取 page=%d），或降低 --concurrency。"
                      % (count, FINES_BOOK_PAGE, PERF_BOOK_POOL_SIZE, PERF_BOOK_KEYWORD, len(ids), FINES_BOOK_PAGE))
    return ids[:count], None


def _get_unpaid_fines(base_url, token, reader_id):
    """GET /fines?page=1&size=50&status=1&userId=<readerId> 取该读者未缴罚金列表。

    返回 (ok, ms, hs, et, detail, bc, records)；ok=True 时 records 为 data.records 列表。
    code=200 但缺少 data.records 列表 → 记为 write_bad_response（ok=False）。
    """
    path = "/fines?page=1&size=%d&status=%d&userId=%d" % (
        FINES_FINE_PAGE_SIZE, FINES_FINE_STATUS_UNPAID, reader_id)
    ok, ms, hs, et, detail, bc, payload = do_request_full(base_url, "GET", path, token=token)
    records = None
    if ok:
        data = payload.get("data") if isinstance(payload, dict) else None
        recs = data.get("records") if isinstance(data, dict) else None
        if isinstance(recs, list):
            records = recs
        else:
            ok = False
            et = "write_bad_response"
            detail = "GET /fines 返回 code=200 但缺少 data.records 列表（readerId=%s）" % reader_id
    return ok, ms, hs, et, detail, bc, records


def _get_book_detail(base_url, token, book_id):
    """GET /books/{bookId} 取图书详情 data（用于构造 PUT /books/{id} 的 BookDTO body）。

    返回 (ok, ms, hs, et, detail, bc, book)；ok=True 时 book 为含整数 totalStock/stock 的详情 dict，
    否则（含 code=200 但结构异常）book=None。
    """
    path = "/books/%d" % book_id
    ok, ms, hs, et, detail, bc, payload = do_request_full(base_url, "GET", path, token=token)
    book = None
    if ok:
        data = payload.get("data") if isinstance(payload, dict) else None
        if (isinstance(data, dict) and isinstance(data.get("totalStock"), int)
                and isinstance(data.get("stock"), int)):
            book = data
        else:
            ok = False
            et = "write_bad_response"
            detail = "GET %s 返回 code=200 但缺少 data 或 totalStock/stock 字段" % path
    return ok, ms, hs, et, detail, bc, book


def _build_book_update_body(detail, bump=1):
    """按 BookDTO 的 12 个字段构造 PUT /books/{id} body：totalStock 与 stock 同 +bump，其余原样回填。"""
    return {
        "isbn": detail.get("isbn"),
        "title": detail.get("title"),
        "author": detail.get("author"),
        "categoryId": detail.get("categoryId"),
        "publisherId": detail.get("publisherId"),
        "publishDate": detail.get("publishDate"),
        "price": detail.get("price"),
        "totalStock": detail.get("totalStock") + bump,
        "stock": detail.get("stock") + bump,
        "location": detail.get("location"),
        "cover": detail.get("cover"),
        "description": detail.get("description"),
    }


class _NullStats:
    """预检探针用的空统计收集器：与 Stats.record 同签名但不计入负载统计。"""

    def record(self, *args, **kwargs):
        pass


def run_fines_cycle(idx, start_mono, stats, tokens, base_url, reader_ids, fines_book_pool):
    """执行一次罚金/赔偿写子任务 C（权重 20）：
    「结算未缴罚金 → 借书 → 赔偿登记 → 定位罚金 id → 缴款 → 补回库存」。

    - 全部请求使用 librarian01 令牌；worker idx 独占 reader_ids[idx] 与 fines_book_pool[idx]
      （每 worker 1 读者 + 1 本赔偿专用图书，避免并发覆盖库存）。
    - 步骤一（每轮开头）：GET /fines 查该读者未缴罚金，按 id 升序逐条 PUT /fines/{id}/pay；
      单条首次失败按原错误类型记一次并重试 1 次（重新取令牌），仍失败记 write_compensation_failed 并结束本轮
      （ReaderPolicyService.assertUnpaidWithinLimit 默认 max_unpaid=0 有未缴即禁借，需先结算恢复）。
    - 步骤二：POST /borrow；失败或 code=200 缺 data.id（write_bad_response）结束本轮。
    - 步骤三：POST /fines/compensate（amount=1.00、type=2 破损赔偿、remark 固定）；失败时以
      POST /return 退回在借记录（还书失败重试 1 次，仍失败在触发补偿的端点 POST /fines/compensate 下
      记 write_compensation_failed）并结束本轮。
    - 步骤四：GET /fines 定位 borrowId==recordId 的未缴罚金，取 id 最大者为 fineId；GET 失败或找不到匹配
      （write_bad_response）时记录真实失败（GET 失败记辅助 GET 失败）并保存错误信息，但不提前结束本轮——
      跳过步骤五缴款、继续执行步骤六补库存（借阅记录已是 COMPENSATED，不补库存 book.stock 会永久少 1），
      末尾返回该失败（未缴罚金留待下一轮步骤一结算）。
    - 步骤五：仅步骤四定位成功时执行；PUT /fines/{id}/pay；首次失败重试 1 次（重新取令牌），仍失败记
      write_compensation_failed；无论缴款成败都继续步骤六（借阅记录已是 COMPENSATED，必须补库存）。
    - 步骤六：GET /books/{id} 取最新详情 → PUT /books/{id} 使 totalStock 与 stock 同 +1。
      账目依据：BookServiceImpl.update 校验 totalStock - stock == 在借+已赔偿数；本子任务每轮
      借出（stock-1）→ 赔偿（库存不回补，已赔偿+1）→ totalStock 与 stock 同 +1，差值同步 +1、账目守恒，
      stock 恢复原值保证下一轮可借，可无限循环。PUT 首次失败重新 GET 最新详情后再 PUT 重试 1 次，仍失败记
      write_compensation_failed。stats.record 的 PUT 记录必须对应真实 PUT 请求：GET 失败（首次或重试前）
      只记辅助 GET 失败、不虚增 PUT 计数，detail 提示无法构造 PUT body、book.stock/totalStock 未回补、
      需人工补库存或重建 perf 库。

    返回 (ok, err_msg)：负载阶段忽略返回值（每次真实请求已如实计入 stats）；预检探针复用同一函数并检查返回值。
    """
    reader_id = reader_ids[idx]
    book_id = fines_book_pool[idx]
    account = "librarian01"

    # 步骤一：先结算该读者名下未缴罚金（每轮开头）
    ok, ms, hs, et, detail, bc, records = _get_unpaid_fines(
        base_url, tokens.token_for(account), reader_id)
    minute = _perf_minute(start_mono)
    if not ok:
        detail_full = "结算前查询未缴罚金失败（readerId=%s）：%s" % (reader_id, detail or "")
        stats.record(FINES_AUX_GET_FINES, False, ms, hs, et, detail_full, bc, minute)
        return False, "步骤一 GET /fines 失败（readerId=%s）：HTTP %s / %s / %s" % (
            reader_id, hs, et, detail)
    stats.record(FINES_AUX_GET_FINES, True, ms, hs, None, None, bc, minute)
    unpaid_ids = []
    for item in records:
        if not isinstance(item, dict):
            continue
        fid = item.get("id")
        if isinstance(fid, int) and not isinstance(fid, bool):
            unpaid_ids.append(fid)
    unpaid_ids.sort()
    for fid in unpaid_ids:
        pok, pms, phs, pet, pdetail, pbc, _pp = do_request_full(
            base_url, "PUT", "/fines/%d/pay" % fid, token=tokens.token_for(account))
        minute = _perf_minute(start_mono)
        if pok:
            stats.record(FINES_EP_PAY, True, pms, phs, None, None, pbc, minute)
            continue
        first_detail = "结算未缴罚金失败（fineId=%s readerId=%s）：%s" % (fid, reader_id, pdetail or "")
        stats.record(FINES_EP_PAY, False, pms, phs, pet, first_detail, pbc, minute)
        pok2, pms2, phs2, pet2, pdetail2, pbc2, _pp2 = do_request_full(
            base_url, "PUT", "/fines/%d/pay" % fid, token=tokens.token_for(account))
        minute = _perf_minute(start_mono)
        if pok2:
            stats.record(FINES_EP_PAY, True, pms2, phs2, None, None, pbc2, minute)
            continue
        detail2 = "结算未缴罚金补偿重试 1 次仍失败（fineId=%s readerId=%s；首次 %s: %s；重试 %s: %s）" % (
            fid, reader_id, pet, (pdetail or "")[:100], pet2, (pdetail2 or "")[:100])
        stats.record(FINES_EP_PAY, False, pms2, phs2, "write_compensation_failed", detail2, pbc2, minute)
        return False, ("步骤一结算未缴罚金失败（fineId=%s readerId=%s，补偿重试 1 次仍失败）：首次 HTTP %s / %s / %s；"
                       "重试 HTTP %s / %s / %s" % (fid, reader_id, phs, pet, pdetail, phs2, pet2, pdetail2))

    # 步骤二：借书
    ok, ms, hs, et, detail, bc, payload = do_request_full(
        base_url, "POST", "/borrow", token=tokens.token_for(account),
        body={"userId": reader_id, "bookId": book_id})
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
    else:
        detail = "借书失败（readerId=%s bookId=%s）：%s" % (reader_id, book_id, detail or "")
    minute = _perf_minute(start_mono)
    stats.record(FINES_EP_BORROW, ok, ms, hs, et, detail, bc, minute)
    if not ok:
        return False, "步骤二 POST /borrow 失败（readerId=%s bookId=%s）：HTTP %s / %s / %s" % (
            reader_id, book_id, hs, et, detail)
    record_id = rec_id

    # 步骤三：赔偿登记
    bok, bms, bhs, bet, bdetail, bbc, _bp = do_request_full(
        base_url, "POST", "/fines/compensate", token=tokens.token_for(account),
        body={"recordId": record_id, "amount": FINES_FINE_AMOUNT, "type": FINES_FINE_TYPE,
              "remark": FINES_FINE_REMARK})
    minute = _perf_minute(start_mono)
    if bok:
        stats.record(FINES_EP_COMPENSATE, True, bms, bhs, None, None, bbc, minute)
    else:
        first_detail = "赔偿登记失败（recordId=%s readerId=%s bookId=%s）：%s" % (
            record_id, reader_id, book_id, bdetail or "")
        stats.record(FINES_EP_COMPENSATE, False, bms, bhs, bet, first_detail, bbc, minute)
        # 赔偿登记失败 → 借阅记录仍为在借：立即 POST /return 退回（恢复库存与在借数）；
        # 还书失败重试 1 次（重新取令牌），仍失败记 write_compensation_failed（按「记在触发补偿的端点」约定
        # 记在 POST /fines/compensate 下；POST /return 不是本模式的统计端点）
        rok, rms, rhs, ret, rdetail, rbc, _rp = do_request_full(
            base_url, "POST", "/return", token=tokens.token_for(account), body={"recordId": record_id})
        if not rok:
            rok2, rms2, rhs2, ret2, rdetail2, rbc2, _rp2 = do_request_full(
                base_url, "POST", "/return", token=tokens.token_for(account), body={"recordId": record_id})
            if not rok2:
                minute = _perf_minute(start_mono)
                detail2 = ("赔偿登记失败后的补偿还书（POST /return）重试 1 次仍失败（recordId=%s bookId=%s；"
                           "首次 %s: %s；重试 %s: %s）；借阅记录仍为在借、库存未回补，需人工归还或重建 perf 库") % (
                    record_id, book_id, ret, (rdetail or "")[:100], ret2, (rdetail2 or "")[:100])
                stats.record(FINES_EP_COMPENSATE, False, rms2, rhs2,
                             "write_compensation_failed", detail2, rbc2, minute)
                return False, "步骤三 " + detail2
        return False, ("步骤三 POST /fines/compensate 失败（recordId=%s readerId=%s）：HTTP %s / %s / %s（已尝试补偿还书）"
                       % (record_id, reader_id, bhs, bet, bdetail))

    # 步骤四：定位本次赔偿生成的未缴罚金 id（取 borrowId==recordId 中 id 最大者）。
    # 定位失败（GET 失败或找不到匹配）不提前结束本轮：记录真实失败并保存 locate_err，跳过步骤五缴款，
    # 仍继续步骤六补库存（借阅记录已是 COMPENSATED），末尾返回定位失败。
    gok, gms, ghs, g_et, gdetail, gbc, records = _get_unpaid_fines(
        base_url, tokens.token_for(account), reader_id)
    minute = _perf_minute(start_mono)
    fine_id = None
    locate_err = None
    if not gok:
        detail_full = "定位罚金前查询未缴罚金失败（readerId=%s recordId=%s）：%s" % (reader_id, record_id, gdetail or "")
        stats.record(FINES_AUX_GET_FINES, False, gms, ghs, g_et, detail_full, gbc, minute)
        locate_err = "步骤四 GET /fines 失败（readerId=%s recordId=%s）：HTTP %s / %s / %s" % (
            reader_id, record_id, ghs, g_et, gdetail)
    else:
        stats.record(FINES_AUX_GET_FINES, True, gms, ghs, None, None, gbc, minute)
        for item in records:
            if not isinstance(item, dict):
                continue
            try:
                bid_int = int(item.get("borrowId"))
                fid_int = int(item.get("id"))
            except (TypeError, ValueError):
                continue
            if bid_int == record_id and (fine_id is None or fid_int > fine_id):
                fine_id = fid_int
        if fine_id is None:
            detail_full = "未找到 borrowId=%s 对应的未缴罚金记录（readerId=%s，未缴列表共 %d 条）" % (
                record_id, reader_id, len(records))
            stats.record(FINES_AUX_GET_FINES, False, gms, ghs, "write_bad_response", detail_full, gbc, minute)
            locate_err = ("步骤四定位罚金失败：%s；该罚金留待下一轮步骤一结算，请检查后端 /fines 过滤与 "
                          "/fines/compensate 落库。" % detail_full)

    # 步骤五：缴款（无 body）；仅定位成功时执行。首次失败重试 1 次（重新取令牌）；无论缴款成败都继续步骤六
    pay_err = None
    if locate_err is None:
        pay_path = "/fines/%d/pay" % fine_id
        pok, pms, phs, pet, pdetail, pbc, _pp = do_request_full(
            base_url, "PUT", pay_path, token=tokens.token_for(account))
        minute = _perf_minute(start_mono)
        if pok:
            stats.record(FINES_EP_PAY, True, pms, phs, None, None, pbc, minute)
        else:
            first_detail = "罚金缴款失败（fineId=%s readerId=%s recordId=%s）：%s" % (
                fine_id, reader_id, record_id, pdetail or "")
            stats.record(FINES_EP_PAY, False, pms, phs, pet, first_detail, pbc, minute)
            pok2, pms2, phs2, pet2, pdetail2, pbc2, _pp2 = do_request_full(
                base_url, "PUT", pay_path, token=tokens.token_for(account))
            minute = _perf_minute(start_mono)
            if pok2:
                stats.record(FINES_EP_PAY, True, pms2, phs2, None, None, pbc2, minute)
            else:
                detail2 = "罚金缴款补偿重试 1 次仍失败（fineId=%s readerId=%s recordId=%s；首次 %s: %s；重试 %s: %s）" % (
                    fine_id, reader_id, record_id, pet, (pdetail or "")[:100], pet2, (pdetail2 or "")[:100])
                stats.record(FINES_EP_PAY, False, pms2, phs2, "write_compensation_failed", detail2, pbc2, minute)
                pay_err = detail2

    # 步骤六：补回库存（无论缴款成败都执行：借阅记录已是 COMPENSATED，必须补库存；
    # 账目守恒依据见函数说明：totalStock 与 stock 同 +1，差值同步 +1、stock 回到借前值）
    gok, gms, ghs, g_et, gdetail, gbc, book = _get_book_detail(
        base_url, tokens.token_for(account), book_id)
    minute = _perf_minute(start_mono)
    if not gok:
        detail_full = ("补库存前查询图书详情失败（bookId=%s recordId=%s fineId=%s）：%s；"
                       "GET /books/%d 失败无法构造 PUT body；book.stock/totalStock 未回补，需人工补库存或重建 perf 库"
                       % (book_id, record_id, fine_id if fine_id is not None else "未定位", gdetail or "", book_id))
        stats.record(FINES_AUX_GET_BOOK, False, gms, ghs, g_et, detail_full, gbc, minute)
        return False, "步骤六 " + detail_full
    stats.record(FINES_AUX_GET_BOOK, True, gms, ghs, None, None, gbc, minute)
    put_path = "/books/%d" % book_id
    uok, ums, uhs, uet, udetail, ubc, _up = do_request_full(
        base_url, "PUT", put_path, token=tokens.token_for(account), body=_build_book_update_body(book))
    minute = _perf_minute(start_mono)
    if uok:
        stats.record(FINES_EP_BOOK_UPDATE, True, ums, uhs, None, None, ubc, minute)
    else:
        first_detail = "补库存失败（bookId=%s recordId=%s）：%s" % (book_id, record_id, udetail or "")
        stats.record(FINES_EP_BOOK_UPDATE, False, ums, uhs, uet, first_detail, ubc, minute)
        # 重试前重新 GET 最新详情再 PUT，避免用旧值覆盖并发变更
        g2ok, g2ms, g2hs, g2et, g2detail, g2bc, book2 = _get_book_detail(
            base_url, tokens.token_for(account), book_id)
        minute = _perf_minute(start_mono)
        if not g2ok:
            detail_full = ("PUT 重试前重新查询图书详情失败（bookId=%s recordId=%s）：%s；"
                           "重新 GET /books/%d 失败无法构造 PUT body；book.stock/totalStock 未回补，需人工补库存或重建 perf 库"
                           % (book_id, record_id, g2detail or "", book_id))
            stats.record(FINES_AUX_GET_BOOK, False, g2ms, g2hs, g2et, detail_full, g2bc, minute)
            return False, "步骤六 " + detail_full
        stats.record(FINES_AUX_GET_BOOK, True, g2ms, g2hs, None, None, g2bc, minute)
        uok2, ums2, uhs2, uet2, udetail2, ubc2, _up2 = do_request_full(
            base_url, "PUT", put_path, token=tokens.token_for(account),
            body=_build_book_update_body(book2))
        minute = _perf_minute(start_mono)
        if uok2:
            stats.record(FINES_EP_BOOK_UPDATE, True, ums2, uhs2, None, None, ubc2, minute)
        else:
            detail2 = ("补库存补偿重试 1 次仍失败（bookId=%s recordId=%s；首次 %s: %s；重试 %s: %s）；"
                       "book.stock/totalStock 未回补，需人工补库存或重建 perf 库") % (
                book_id, record_id, uet, (udetail or "")[:100], uet2, (udetail2 or "")[:100])
            stats.record(FINES_EP_BOOK_UPDATE, False, ums2, uhs2, "write_compensation_failed", detail2, ubc2, minute)
            return False, "步骤六 " + detail2
    if locate_err:
        return False, locate_err
    if pay_err:
        return False, "步骤五 " + pay_err
    return True, None


def run_fines_probe(base_url, tokens, reader_id, book_id):
    """写负载预检：用 librarian01 真实做 1 轮罚金/赔偿周期 C（与负载阶段共用 run_fines_cycle，不计入 Stats）。

    探针会真实写库 1 轮：1 条 COMPENSATED 借阅记录、1 条已缴罚金（type=2 破损赔偿）、1 条 FINE_UNPAID 站内通知、
    BORROW/COMPENSATE/PAY/BOOK_UPDATE 操作日志，且 book.totalStock +1、stock 回到借前值。
    返回 (ok, err_msg)；失败时提示可能残留的记录与建议重建 perf 库。
    """
    ok, err = run_fines_cycle(0, time.monotonic(), _NullStats(), tokens, base_url, [reader_id], [book_id])
    if not ok:
        return False, ("罚金/赔偿写负载探针失败：%s。探针可能已写入部分记录（如 COMPENSATED 借阅、未缴罚金或"
                       "未回补的 book.stock/totalStock）；请检查后端状态，必要时执行 seed_perf.py --profile M|L "
                       "重建 perf 库后再跑。" % (err or "未知错误"))
    return True, None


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


def adapt_markdown_for_writes_fines(md):
    """把 perf_common.render_markdown 里写死的「只读口径」文案替换为罚金/赔偿写负载（--writes-fines）口径。

    与 adapt_markdown_for_writes 同法：perf_common.py 不在改动范围，故在 run_perf.py 内做定点替换；
    每条目标不存在时打印警告（不静默失败）。
    """
    pairs = [
        ("- 写操作：未启用（全部为只读接口 + 周期性重新登录）",
         "- 写操作：已启用 --writes-fines（读:写 = 80:20；写负载 = 罚金/赔偿子任务 C（权重 20）："
         "借书→赔偿登记→罚金缴款→补回库存，全部请求用 librarian01 账号；另含 2 个辅助只读端点 "
         "GET /fines?page=1&size=50&status=1&userId={id} 与 GET /books/{id}（展示权重 0，不参与任务选择）；"
         "周期性重新登录）\n"
         "- 写负载副作用：每轮新增 COMPENSATED 借阅记录 1 条、已缴罚金 1 条（type=2 破损赔偿）、"
         "FINE_UNPAID 站内通知 1 条、操作日志若干（BORROW/COMPENSATE/PAY/BOOK_UPDATE 等）；"
         "`book.totalStock` 每轮 +1、`book.stock` 回原值（账目守恒可无限循环）；读者 `borrowed_count` 净 0；"
         "仅用于专用库（library_db_perf / *_perf），请勿对演示库运行\n"
         "- 写负载预检：1 次真实罚金/赔偿周期探针（借书→赔偿登记→定位罚金→缴款→补回库存；"
         "真实写库 1 轮且不计入负载统计）"),
        ("（认证路径固有行为）；除登录外不调用业务写接口。",
         "（认证路径固有行为）；按权重混入 罚金/赔偿写负载（权重 20，librarian01："
         "借书→赔偿登记→罚金缴款→补回库存；读:写 = 80:20）。"),
        ("预检（登录与各接口探活）不计入负载统计；",
         "预检（登录、各接口探活与罚金/赔偿周期探针）不计入负载统计；"),
        ("本版本未实现写负载与 firstscreen（首屏 FCP/LCP）。",
         "firstscreen（首屏 FCP/LCP）尚未实现。"),
    ]
    for old, new in pairs:
        if old not in md:
            print("[警告] summary.md 罚金/赔偿写负载文案适配未命中：%r" % old[:48])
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
    elif args.writes_fines:
        print("写操作       : 启用 --writes-fines（读:写 = 80:20（8:2）；写负载 = 罚金/赔偿子任务 C（权重 20）"
              "「借书→赔偿登记→罚金缴款→补回库存」一种子任务；全部请求用 librarian01 账号）")
        print("写负载数据   : 需要 seed_perf.py --profile M/L 造数产物（perf_reader_0001.. 读者 + 书名含「性能测试」且 stock>0 的图书；"
              "借书池 page=1、预约池 page=2、赔偿池 page=3 三池互不相交，赔偿池每 worker 独占 1 本）")
        print("写负载副作用 : 每轮新增 COMPENSATED 借阅记录 1 条、已缴罚金 1 条（type=2 破损赔偿）、"
              "FINE_UNPAID 站内通知 1 条、操作日志若干（BORROW/COMPENSATE/PAY/BOOK_UPDATE 等）；"
              "book.totalStock 每轮 +1、book.stock 回原值；读者 borrowed_count 净 0；"
              "仅用于专用库 library_db_perf / *_perf，请勿对演示库运行")
        print("写负载预检   : 运行时先做 1 次真实罚金/赔偿周期探针（worker0 读者 + 赔偿书池第 1 本；"
              "真实写库 1 轮且不计入负载统计）")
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
    elif args.writes_fines:
        print("接口计划（读:写 = 80:20，权重合计 100；读接口 24/12/20/12/12 合计 80 + 写任务 C 罚金/赔偿 权重 20；"
              "4 个写端点展示权重各 5 合计 20、2 个辅助端点展示权重 0，均仅用于报告展示）：")
        for e in endpoints_for(False, True):
            if e.get("write"):
                note = "写负载·罚金/赔偿（任务权重 20）：借书→赔偿登记→罚金缴款→补回库存"
                print("  [权重 %2d] %-6s %-24s 账号=%-14s （%s）" % (
                    e["weight"], e["method"], e["path"], e["account"], note))
            elif e.get("auxiliary"):
                print("  [权重 %2d] %-4s %-42s 账号=%s （辅助端点，不参与任务选择）" % (
                    e["weight"], e["method"], e["path"], e["account"]))
            else:
                print("  [权重 %2d] %-4s %s  账号=%s" % (e["weight"], e["method"], e["path"], e["account"]))
        if args.data_profile == "S":
            print("[警告] --writes-fines 需要 seed_perf.py --profile M/L 造数产物；S 演示种子不含 perf_reader_* 与"
                  "「性能测试」图书，运行时预检会失败。")
    else:
        print("接口计划（权重合计 100）：")
        for e in ENDPOINTS:
            print("  [权重 %2d] %-4s %s  账号=%s" % (e["weight"], e["method"], e["path"], e["account"]))
    print("=" * 72)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="LibMS 统一性能压测 runner（默认只读负载；--writes 可混入 借书→续借→还书（权重 12）+ "
                    "预约→取消（权重 8）两种写子任务；--writes-fines 可混入 罚金/赔偿子任务 C（权重 20）；"
                    "两者互斥；light / medium / soak；firstscreen 尚未实现）。",
        epilog="示例：python test/perf/run_perf.py --profile soak --duration 30m "
               "--env-desc \"2C2G (Docker 限额模拟)\"。"
               "默认时长：light=30s、medium=60s、soak=30m；默认并发：light=8、medium=40、soak=20。"
               "默认只发只读 GET 请求 + 登录，不调用借书/续借/还书等写接口；"
               "登录成功会由后端写一条 LOGIN 审计日志。firstscreen（首屏 FCP/LCP）尚未实现。"
               "--writes / --writes-fines 默认关且互斥，仅用于专用 perf 库（library_db_perf / *_perf），"
               "会写 operation_log/borrow_record/fine_record/reservation/notification。")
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
                             "仅用于专用库（library_db_perf / *_perf），请勿对演示库运行；与 --writes-fines 互斥")
    parser.add_argument("--writes-fines", action="store_true",
                        help="启用罚金/赔偿写负载（默认关；与 --writes 互斥）：读:写 = 80:20，写负载为子任务 C "
                             "「借书→赔偿登记→罚金缴款→补回库存」（权重 20，全部请求用 librarian01）："
                             "每轮先结算该读者未缴罚金，再 POST /borrow → POST /fines/compensate（1.00 元破损赔偿）→ "
                             "GET /fines 定位罚金 id → PUT /fines/{id}/pay → GET /books/{id} → "
                             "PUT /books/{id} 使 totalStock 与 stock 同 +1 补回库存；"
                             "需 seed_perf.py --profile M/L 造数产物（perf 读者 + 书名含「性能测试」的可借图书；"
                             "借书池 page=1、预约池 page=2、赔偿池 page=3 互不相交）；"
                             "会写 operation_log/borrow_record/fine_record/notification，"
                             "仅用于专用库（library_db_perf / *_perf），请勿对演示库运行")
    parser.add_argument("--dry-run", action="store_true",
                        help="只打印负载计划（URL/并发/时长/输出路径）后退出 0，不联网/不写文件")
    args = parser.parse_args(argv)

    if args.writes and args.writes_fines:
        print("[ERROR] --writes 与 --writes-fines 互斥，不能同时启用：--writes 覆盖「借书→续借→还书 + 预约→取消」，"
              "--writes-fines 覆盖「借书→赔偿登记→罚金缴款→补回库存」；需要覆盖两类写负载时请分别运行两次。")
        return 2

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
    writes_fines_enabled = bool(args.writes_fines)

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
        fines_book_pool = []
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
        elif writes_fines_enabled:
            # 罚金/赔偿写负载预检（--writes-fines）：perf 读者（不登录读者令牌）+ 三池互不相交校验
            # （page=1 借书池 / page=2 预约池仅用于校验，page=3 赔偿池每 worker 独占 1 本）+ 1 轮真实周期探针
            tok_lib = tokens.token_for("librarian01")
            write_reader_ids, _unames, err = resolve_write_readers(base_url, tok_lib, concurrency)
            if err:
                print("[预检失败] %s" % err)
                print("           --writes-fines 同样需要 seed_perf.py --profile M 或 L 的造数产物"
                      "（perf_reader_* 读者 + 书名含「性能测试」的可借图书）。")
                return 2
            fines_book_pool, err = resolve_fines_books(base_url, tok_lib, concurrency)
            if err:
                print("[预检失败] %s" % err)
                return 2
            borrow_pool_all, err = fetch_perf_book_page_ids(base_url, tok_lib, 1)
            if err:
                print("[预检失败] 借书书池（page=1）校验查询失败：%s。--writes-fines 预检需要校验三池互不相交，"
                      "请先对专用库执行 seed_perf.py --profile M 或 L 造数。" % err)
                return 2
            reserve_pool_all, err = fetch_perf_book_page_ids(base_url, tok_lib, 2)
            if err:
                print("[预检失败] 预约书池（page=2）校验查询失败：%s。--writes-fines 预检需要校验三池互不相交，"
                      "请先对专用库执行 seed_perf.py --profile M 或 L 造数。" % err)
                return 2
            pool_overlaps = []
            for label_a, ids_a, label_b, ids_b in (
                    ("借书书池（page=1）", borrow_pool_all, "预约书池（page=2）", reserve_pool_all),
                    ("借书书池（page=1）", borrow_pool_all, "赔偿书池（page=3）", fines_book_pool),
                    ("预约书池（page=2）", reserve_pool_all, "赔偿书池（page=3）", fines_book_pool)):
                ov = sorted(set(ids_a) & set(ids_b))
                if ov:
                    pool_overlaps.append("%s与%s存在交集 %s" % (label_a, label_b, ov[:10]))
            if pool_overlaps:
                print("[预检失败] 三池不相交校验失败：%s；请检查后端图书分页排序是否稳定（默认按 id 倒序）"
                      "或降低 --concurrency 后重试。" % "；".join(pool_overlaps))
                return 2
            fprobe_ok, fprobe_err = run_fines_probe(
                base_url, tokens, write_reader_ids[0], fines_book_pool[0])
            if not fprobe_ok:
                print("[预检失败] %s" % fprobe_err)
                return 2
            print("[预检] 写负载就绪：%d 个可借 perf 读者（每 worker 固定 1 个，对应 %d 并发；全部请求用 librarian01 令牌）、"
                  "%d 本赔偿专用图书（赔偿书池 page=3，与借书书池 page=1、预约书池 page=2 互不相交）；"
                  "罚金/赔偿写负载探针通过（会写库，仅专用库；真实完成 1 轮：1 条 COMPENSATED 借阅记录、"
                  "1 条已缴罚金（type=2 破损赔偿）、FINE_UNPAID 站内通知 1 条、BORROW/COMPENSATE/PAY/BOOK_UPDATE "
                  "操作日志，book.totalStock +1 且 stock 回到借前值；探针不计入负载统计）"
                  % (len(write_reader_ids), concurrency, len(fines_book_pool)))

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
        elif writes_fines_enabled:
            print("[警告] --writes-fines 已启用：读:写 = 80:20，写负载 = 罚金/赔偿子任务 C（权重 20）："
                  "借书→赔偿登记→罚金缴款→补回库存（librarian01 代办；每轮新增 COMPENSATED 借阅 1 条、"
                  "已缴罚金 1 条、FINE_UNPAID 通知 1 条，book.totalStock 每轮 +1、stock 回原值，"
                  "读者 borrowed_count 净 0；仅限专用 perf 库，请勿对演示库运行）")
        print("=" * 72)
        print("LibMS 性能压测：profile=%s 并发=%d 时长=%.0fs 后端=%s" % (
            args.profile, concurrency, duration_s, base_url))
        print("输出目录：%s" % out_dir)
        print("=" * 72)

        tasks, endpoints = build_tasks(writes_enabled, writes_fines_enabled)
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
                elif task["kind"] == "write_reserve_cycle":
                    run_reserve_cycle(idx, start_mono, stats, tokens, base_url,
                                      write_reader_ids, write_reader_usernames,
                                      write_reserve_book_pool)
                else:
                    run_fines_cycle(idx, start_mono, stats, tokens, base_url,
                                    write_reader_ids, fines_book_pool)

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
        elif writes_fines_enabled:
            notes = [
                "只记录本次运行的实际观测值，不是任意环境的性能承诺；口径见 docs/22_性能口径与压测指南.md",
                "延迟分位数仅统计成功请求（HTTP 2xx 且 JSON code==200），最近秩法",
                "读接口 + 罚金/赔偿写子任务 C（读:写 = 80:20 按任务选择权重）：每轮先用 librarian01 结算该读者名下未缴罚金"
                "（GET /fines?page=1&size=50&status=1&userId={id} → 按 id 升序逐条 PUT /fines/{id}/pay，单条失败重试 1 次，"
                "仍失败记 write_compensation_failed 并结束本轮），再 POST /borrow（每 worker 独占 1 读者 + 1 本赔偿专用图书）→ "
                "POST /fines/compensate（amount=1.00 元、type=2 破损赔偿、remark=性能测试赔偿；失败时用 POST /return 退回"
                "在借记录，还书失败重试 1 次，仍失败记 write_compensation_failed 并结束本轮）→ "
                "GET /fines?page=1&size=50&status=1&userId={id} 定位 borrowId==recordId 的未缴罚金（取 id 最大者作为 fineId）→ "
                "PUT /fines/{id}/pay（失败重试 1 次；无论缴款成败都继续）→ GET /books/{id} 取最新详情 → "
                "PUT /books/{id} 使 totalStock 与 stock 同 +1 补回库存（失败时重新 GET 最新详情后重试 1 次；GET 失败或"
                "重试仍失败记 write_compensation_failed）",
                "写负载仅用于专用库（library_db_perf / *_perf）：每轮新增 COMPENSATED 借阅记录 1 条、已缴罚金 1 条"
                "（type=2 破损赔偿）、FINE_UNPAID 站内通知 1 条、操作日志若干（BORROW/COMPENSATE/PAY/BOOK_UPDATE 等）；"
                "book.totalStock 每轮 +1、book.stock 回原值（账目守恒可无限循环）；读者 borrowed_count 净 0；"
                "请勿对演示库运行",
                "写负载预检含 1 次真实罚金/赔偿周期探针（worker0 读者 + 赔偿书池第 1 本；真实写库 1 轮且不计入负载统计）",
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
        elif writes_fines_enabled:
            report["params"].update({
                "writes_fines_enabled": True,
                "write_ratio": "80:20（读:写，按任务选择权重；读接口 24/12/20/12/12 合计 80 + 罚金/赔偿写子任务 C 权重 20）",
                "write_mode": "一种写子任务 C 罚金/赔偿（权重 20，全部请求用 librarian01 令牌）：每轮步骤——"
                              "①先用 GET /fines?page=1&size=50&status=1&userId={id} 结算该读者未缴罚金（按 id 升序 PUT "
                              "/fines/{id}/pay，单条失败重试 1 次，仍失败记 write_compensation_failed 并结束本轮）；"
                              "②POST /borrow（每 worker 独占 1 读者 + 1 本赔偿专用图书 page=3）；"
                              "③POST /fines/compensate（amount=1.00、type=2 破损赔偿、remark=性能测试赔偿；失败时 POST /return "
                              "退回在借记录，还书失败重试 1 次，仍失败记 write_compensation_failed 并结束本轮）；"
                              "④GET /fines 定位 borrowId==recordId 的未缴罚金（取 id 最大者为 fineId）；"
                              "⑤PUT /fines/{id}/pay（失败重试 1 次；无论缴款成败都继续）；"
                              "⑥GET /books/{id} 取详情 → PUT /books/{id} 使 totalStock 与 stock 同 +1 补回库存"
                              "（失败时重新 GET 最新详情后重试 1 次；GET 失败或重试仍失败记 write_compensation_failed）",
                "write_steps": [FINES_EP_BORROW, FINES_EP_COMPENSATE, FINES_EP_PAY, FINES_EP_BOOK_UPDATE],
                "write_fines_cycle_weight": FINES_CYCLE_WEIGHT,
                "write_fines_account": "librarian01",
                "write_fines_reader_count": len(write_reader_ids),
                "write_fines_book_pool_size": len(fines_book_pool),
                "write_fines_fine_amount": FINES_FINE_AMOUNT,
                "write_fines_fine_type": FINES_FINE_TYPE,
                "write_fines_preflight_probe": True,
                "write_fines_book_page": FINES_BOOK_PAGE,
            })
        json_path = os.path.join(out_dir, "summary.json")
        md_path = os.path.join(out_dir, "summary.md")
        with open(json_path, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
            f.write("\n")
        md_text = PC.render_markdown(report)
        if writes_enabled:
            md_text = adapt_markdown_for_writes(md_text)
        elif writes_fines_enabled:
            md_text = adapt_markdown_for_writes_fines(md_text)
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
        elif writes_fines_enabled:
            by_ep = result["by_endpoint"]
            fb = by_ep.get(FINES_EP_BORROW, {})
            fc = by_ep.get(FINES_EP_COMPENSATE, {})
            fp = by_ep.get(FINES_EP_PAY, {})
            fu = by_ep.get(FINES_EP_BOOK_UPDATE, {})
            fg = by_ep.get(FINES_AUX_GET_FINES, {})
            fb2 = by_ep.get(FINES_AUX_GET_BOOK, {})
            print("写负载：罚金/赔偿（权重 20，借书→赔偿登记→罚金缴款→补回库存）POST /borrow 成功 %d/%d；"
                  "POST /fines/compensate 成功 %d/%d；PUT /fines/{id}/pay 成功 %d/%d；PUT /books/{id} 成功 %d/%d；"
                  "辅助 GET /fines 成功 %d/%d；辅助 GET /books/{id} 成功 %d/%d"
                  "（含补偿重试；读:写 = 80:20；仅专用 perf 库）" % (
                      fb.get("success", 0), fb.get("total", 0),
                      fc.get("success", 0), fc.get("total", 0),
                      fp.get("success", 0), fp.get("total", 0),
                      fu.get("success", 0), fu.get("total", 0),
                      fg.get("success", 0), fg.get("total", 0),
                      fb2.get("success", 0), fb2.get("total", 0)))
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

# -*- coding: utf-8 -*-
"""LibMS 统一性能压测 runner（test/perf/run_perf.py）。

用途：按 docs/22_性能口径与压测指南.md 的口径，对运行中的 LibMS 后端发起只读接口的
      持续并发负载，输出环境指纹 + 吞吐/错误率/延迟分位数（p50/p95/p99）+ soak 分段漂移，
      生成 summary.json 与 summary.md。

用法示例：
  python test/perf/run_perf.py --profile light --env-desc "2C4G 本机"
  python test/perf/run_perf.py --profile medium --concurrency 40 --duration 60s
  python test/perf/run_perf.py --profile soak --duration 30m --env-desc "2C2G (Docker 限额模拟)"
  python test/perf/run_perf.py --profile light --dry-run    # 只看计划，不联网/不写文件

前置：
  1. 后端已启动（默认 --base-url http://127.0.0.1:8080；不要用前端端口 5173/8088/9088）
  2. 数据档：S=docs/04 种子；M/L 先跑 test/perf/seed_perf.py --profile M|L 造数
  3. 账号 admin / librarian01（口令 123456，与 docs/04 种子一致；如改过口令请改本脚本 ACCOUNTS）

负载与安全：
  - 全部为只读接口（GET /books、/borrow-records、/stats/overview、/stats/trend）+ 登录取令牌；
    不调用任何业务写接口（借书/还书/续借/预约等），本版本未实现写负载（无 --allow-writes）。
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

# 绕过系统代理直连被测后端，避免本机代理导致 502/超时误判
_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class PerfError(Exception):
    """可预期的用户侧错误（后端不可达、登录失败等），由 main 打印后以退出码 2 结束。"""


def do_request(base_url, method, path, token=None, body=None, timeout=REQUEST_TIMEOUT_S):
    """发一次 HTTP 请求并判定成功/失败。返回 (ok, ms, http_status, err_type, detail, biz_code)。"""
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
            return (False, ms, status, "bad_json", "响应非 JSON（HTTP %s）" % status, None)
        code = j.get("code") if isinstance(j, dict) else None
        if code == 200:
            return (True, ms, status, None, None, 200)
        msg = j.get("msg") if isinstance(j, dict) else None
        return (False, ms, status, "biz_code", "HTTP %s code=%s msg=%s" % (status, code, str(msg)[:120]), code)
    except urllib.error.HTTPError as e:
        try:
            e.read()
        except Exception:
            pass
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, e.code, "http_error", "HTTP %s" % e.code, None)
    except (socket.timeout, TimeoutError):
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, 0, "timeout", "请求超时（>%ss）" % timeout, None)
    except urllib.error.URLError as e:
        ms = (time.perf_counter() - t0) * 1000.0
        if isinstance(e.reason, (socket.timeout, TimeoutError)):
            return (False, ms, 0, "timeout", "请求超时（>%ss）" % timeout, None)
        return (False, ms, 0, "conn_error", str(e.reason)[:200], None)
    except Exception as e:
        ms = (time.perf_counter() - t0) * 1000.0
        return (False, ms, 0, "other_error", "%s: %s" % (type(e).__name__, str(e)[:160]), None)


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

    def preflight(self):
        for name, pwd in self.accounts.items():
            tok = login_once(self.base_url, name, pwd)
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


def print_plan(args, base_url, duration_s, concurrency, out_dir, data_profile_desc):
    print("=" * 72)
    print("[dry-run] run_perf 负载计划（不发起任何网络请求、不访问数据库、不写文件）")
    print("=" * 72)
    print("profile      : %s" % args.profile)
    print("base-url     : %s（应为后端端口；不要用前端端口 5173/8088/9088）" % base_url)
    print("并发         : %d" % concurrency)
    print("时长         : %s（%.1fs）" % (args.duration or PROFILE_DEFAULTS[args.profile]["duration"], duration_s))
    print("写操作       : 无（全部只读接口；仅登录取令牌）")
    print("周期重新登录 : 每 %.0fs（账号：%s）" % (args.relogin_interval, ", ".join(sorted(ACCOUNTS))))
    print("随机种子     : %s" % args.seed)
    print("环境描述     : %s" % (args.env_desc or "（未填写）"))
    print("数据档       : %s" % data_profile_desc)
    print("输出目录     : %s" % out_dir)
    print("接口计划（权重合计 100）：")
    for e in ENDPOINTS:
        print("  [权重 %2d] %-4s %s  账号=%s" % (e["weight"], e["method"], e["path"], e["account"]))
    print("=" * 72)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="LibMS 统一性能压测 runner（只读负载：light / medium / soak；firstscreen 尚未实现）。",
        epilog="示例：python test/perf/run_perf.py --profile soak --duration 30m "
               "--env-desc \"2C2G (Docker 限额模拟)\"。"
               "默认时长：light=30s、medium=60s、soak=30m；默认并发：light=8、medium=40、soak=20。"
               "本工具只发只读 GET 请求 + 登录，不调用借书/还书/续借等写接口；"
               "登录成功会由后端写一条 LOGIN 审计日志。firstscreen（首屏 FCP/LCP）尚未实现。")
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

        env = PC.collect_env(args.env_desc)
        os.makedirs(out_dir, exist_ok=True)
        gitignore = os.path.join(out_dir, ".gitignore")
        if not os.path.exists(gitignore):
            with open(gitignore, "w", encoding="utf-8") as f:
                f.write("*\n")

        print("=" * 72)
        print("LibMS 性能压测：profile=%s 并发=%d 时长=%.0fs 后端=%s" % (
            args.profile, concurrency, duration_s, base_url))
        print("输出目录：%s" % out_dir)
        print("=" * 72)

        stats = Stats(ENDPOINTS)
        cum = []
        acc = 0
        for e in ENDPOINTS:
            acc += e["weight"]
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
                ep = ENDPOINTS[min(pick, len(ENDPOINTS) - 1)]
                tok = tokens.token_for(ep["account"])
                ok, ms, hs, et, detail, bc = do_request(base_url, ep["method"], ep["path"], token=tok)
                minute = int(max(0.0, time.monotonic() - start_mono) // 60.0)
                stats.record(ep["name"], ok, ms, hs, et, detail, bc, minute)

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
        result = PC.build_result(stats, ENDPOINTS, duration_actual, login_info)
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
                "writes_enabled": False,
                "accounts": sorted(ACCOUNTS.keys()),
                "endpoints": [dict(e) for e in ENDPOINTS],
            },
            "result": result,
            "notes": [
                "只记录本次运行的实际观测值，不是任意环境的性能承诺；口径见 docs/22_性能口径与压测指南.md",
                "延迟分位数仅统计成功请求（HTTP 2xx 且 JSON code==200），最近秩法",
                "全部为只读接口 + 周期性重新登录；不调用业务写接口",
                "firstscreen（首屏 FCP/LCP）尚未实现，本报告不含首屏数字",
            ],
        }
        json_path = os.path.join(out_dir, "summary.json")
        md_path = os.path.join(out_dir, "summary.md")
        with open(json_path, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
            f.write("\n")
        with open(md_path, "w", encoding="utf-8") as f:
            f.write(PC.render_markdown(report))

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

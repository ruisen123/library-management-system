# -*- coding: utf-8 -*-
"""test/perf 公共工具（仅标准库）：项目根定位、分位数/延迟统计、时长解析、环境指纹、
压测结果汇总（build_result）与报告渲染（render_markdown）。

被 seed_perf.py / run_perf.py 共用；不包含业务数据，也不访问网络/数据库。
"""
import array
import os
import platform
import shutil
import subprocess


def find_project_root(start=None):
    """从脚本目录向上查找含 docs/04_数据库设计.sql 的目录作为项目根。"""
    d = os.path.dirname(os.path.abspath(start or __file__))
    for _ in range(8):
        if os.path.isfile(os.path.join(d, "docs", "04_数据库设计.sql")):
            return d
        parent = os.path.dirname(d)
        if parent == d:
            break
        d = parent
    raise RuntimeError("找不到项目根目录（未找到 docs/04_数据库设计.sql）")


def percentile(sorted_vals, p):
    """最近秩法（nearest-rank）：与 test/perf/bench_api.py 的 pct() 口径一致。"""
    n = len(sorted_vals)
    if n == 0:
        return 0.0
    k = max(0, min(n - 1, int(round((p / 100.0) * n + 0.5)) - 1))
    return sorted_vals[k]


def latency_stats_sorted(s):
    """s: 已升序排列的延迟毫秒序列。返回 p50/p95/p99/avg/max（ms）。"""
    n = len(s)
    if n == 0:
        return {"count": 0, "p50_ms": 0.0, "p95_ms": 0.0, "p99_ms": 0.0, "avg_ms": 0.0, "max_ms": 0.0}
    return {
        "count": n,
        "p50_ms": round(percentile(s, 50), 3),
        "p95_ms": round(percentile(s, 95), 3),
        "p99_ms": round(percentile(s, 99), 3),
        "avg_ms": round(sum(s) / n, 3),
        "max_ms": round(s[-1], 3),
    }


def latency_stats(values):
    """values: 毫秒延迟可迭代对象（仅成功请求）。"""
    return latency_stats_sorted(sorted(values))


def parse_duration(text):
    """解析 30s / 5m / 1h / 90（无单位=秒）；非法抛 ValueError。"""
    t = str(text).strip().lower()
    if not t:
        raise ValueError("时长不能为空")
    unit = t[-1]
    if unit in ("s", "m", "h"):
        num, factor = t[:-1], {"s": 1.0, "m": 60.0, "h": 3600.0}[unit]
    else:
        num, factor = t, 1.0
    try:
        val = float(num)
    except ValueError:
        raise ValueError("无法解析时长 %r（示例：30s / 5m / 1h / 30m）" % text)
    if val <= 0:
        raise ValueError("时长必须大于 0：%r" % text)
    return val * factor


def fmt_duration(seconds):
    """把秒数格式化为 1.2s / 2m05s / 1h02m03s。"""
    s = float(seconds)
    if s < 60:
        return "%.1fs" % s
    m, sec = divmod(int(round(s)), 60)
    if m < 60:
        return "%dm%02ds" % (m, sec)
    h, m = divmod(m, 60)
    return "%dh%02dm%02ds" % (h, m, sec)


def memory_total_bytes():
    """尽力而为获取物理内存总量（字节）：psutil → /proc/meminfo → Windows API → sysctl。失败返回 None。"""
    try:
        import psutil  # 可选；未安装则忽略
        return int(psutil.virtual_memory().total)
    except Exception:
        pass
    try:
        if os.path.isfile("/proc/meminfo"):
            with open("/proc/meminfo", encoding="utf-8") as f:
                for line in f:
                    if line.startswith("MemTotal:"):
                        return int(line.split()[1]) * 1024
    except Exception:
        pass
    if os.name == "nt":
        try:
            import ctypes

            class _MemStatus(ctypes.Structure):
                _fields_ = [
                    ("dwLength", ctypes.c_ulong),
                    ("dwMemoryLoad", ctypes.c_ulong),
                    ("ullTotalPhys", ctypes.c_ulonglong),
                    ("ullAvailPhys", ctypes.c_ulonglong),
                    ("ullTotalPageFile", ctypes.c_ulonglong),
                    ("ullAvailPageFile", ctypes.c_ulonglong),
                    ("ullTotalVirtual", ctypes.c_ulonglong),
                    ("ullAvailVirtual", ctypes.c_ulonglong),
                    ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
                ]

            st = _MemStatus()
            st.dwLength = ctypes.sizeof(_MemStatus)
            if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(st)):
                return int(st.ullTotalPhys)
        except Exception:
            pass
    try:
        r = subprocess.run(["sysctl", "-n", "hw.memsize"], capture_output=True, text=True, timeout=3)
        if r.returncode == 0 and r.stdout.strip().isdigit():
            return int(r.stdout.strip())
    except Exception:
        pass
    return None


def cmd_version(cmd):
    """探测外部命令版本（取 stdout/stderr 第一行）；命令不存在/失败返回 None。"""
    if not shutil.which(cmd[0]):
        return None
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=4,
                           encoding="utf-8", errors="replace")
        out = (r.stdout or r.stderr or "").strip().splitlines()
        return out[0].strip() if out else None
    except Exception:
        return None


def collect_env(env_desc=""):
    """采集环境指纹（尽力而为、失败不致命）。"""
    mem = memory_total_bytes()
    return {
        "env_desc": env_desc or "",
        "os": platform.platform(),
        "system": platform.system(),
        "release": platform.release(),
        "machine": platform.machine(),
        "cpu_count": os.cpu_count(),
        "memory_total_bytes": mem,
        "memory_total_gb": round(mem / (1024.0 ** 3), 2) if mem else None,
        "python": platform.python_version(),
        "node": cmd_version(["node", "--version"]),
        "java": cmd_version(["java", "-version"]),
        "mysql": cmd_version(["mysql", "--version"]),
        "docker": cmd_version(["docker", "--version"]),
    }


def build_result(stats, endpoints, duration_actual_s, login_info):
    """把 run_perf.Stats 汇总成可序列化结果（含按接口细分、逐分钟分段与漂移）。"""
    with stats.lock:
        total, success, errors = stats.total, stats.success, stats.errors
        lat = latency_stats(stats.lat)
        err_types = dict(sorted(stats.err_types.items(), key=lambda kv: (-kv[1], kv[0])))
        http_status = dict(sorted(stats.http_status.items()))
        biz_codes = dict(sorted(stats.biz_codes.items()))
        samples = list(stats.error_samples)
        by_ep_raw = stats.by_ep
        seg_raw = stats.segments

    by_endpoint = {}
    for e in endpoints:
        d = by_ep_raw[e["name"]]
        by_endpoint[e["name"]] = {
            "method": e["method"], "path": e["path"], "account": e["account"], "weight": e["weight"],
            "total": d["total"], "success": d["success"], "errors": d["errors"],
            "error_rate": round(d["errors"] / d["total"], 6) if d["total"] else 0.0,
            "latency_ms": latency_stats(d["lat"]),
        }

    def seg_dur(idx):
        return min(60.0, max(0.0, duration_actual_s - idx * 60.0))

    segments = []
    for idx in sorted(seg_raw):
        d = seg_raw[idx]
        dur = seg_dur(idx)
        segments.append({
            "minute": idx, "duration_s": round(dur, 3),
            "total": d["total"], "success": d["success"], "errors": d["errors"],
            "error_rate": round(d["errors"] / d["total"], 6) if d["total"] else 0.0,
            "throughput_rps": round(d["success"] / dur, 3) if dur > 0 else 0.0,
            "latency_ms": latency_stats(d["lat"]),
        })

    drift = None
    if len(seg_raw) >= 2:
        k = max(1, len(seg_raw) // 3)
        order = sorted(seg_raw)
        front_idx, back_idx = order[:k], order[-k:]

        def _combine(idxs):
            lat_arr = array.array("d")
            tot = suc = err = 0
            dur = 0.0
            for i in idxs:
                d = seg_raw[i]
                tot += d["total"]
                suc += d["success"]
                err += d["errors"]
                lat_arr.extend(d["lat"])
                dur += seg_dur(i)
            return {
                "segments": idxs, "total": tot, "success": suc, "errors": err,
                "error_rate": round(err / tot, 6) if tot else 0.0,
                "throughput_rps": round(suc / dur, 3) if dur > 0 else 0.0,
                "latency_ms": latency_stats(lat_arr),
            }

        front, back = _combine(front_idx), _combine(back_idx)
        drift = {
            "front": front, "back": back,
            "p95_delta_ms": round(back["latency_ms"]["p95_ms"] - front["latency_ms"]["p95_ms"], 3),
            "avg_delta_ms": round(back["latency_ms"]["avg_ms"] - front["latency_ms"]["avg_ms"], 3),
            "throughput_delta_rps": round(back["throughput_rps"] - front["throughput_rps"], 3),
        }

    return {
        "total": total, "success": success, "errors": errors,
        "error_rate": round(errors / total, 6) if total else 0.0,
        "throughput_rps": round(success / duration_actual_s, 3) if duration_actual_s > 0 else 0.0,
        "latency_ms": lat,
        "error_types": err_types,
        "http_status": http_status,
        "biz_codes": biz_codes,
        "error_samples": samples,
        "login": login_info,
        "by_endpoint": by_endpoint,
        "segments": segments,
        "drift": drift,
    }


def render_markdown(report):
    """生成人读摘要 summary.md。"""
    lines = []
    a = lines.append
    p = report["params"]
    r = report["result"]
    env = report["env"]
    a("# LibMS 性能压测报告（run_perf.py）")
    a("")
    a("- 生成时间：%s" % report["generated_at"])
    a("- Profile：`%s`（并发 %d，目标时长 %s，实际 %.2fs）" % (
        p["profile"], p["concurrency"], p["duration_arg"], p["duration_actual_s"]))
    a("- 环境描述（--env-desc）：%s" % (p["env_desc"] or "（未填写）"))
    a("- 数据档：%s" % p["data_profile_desc"])
    a("- 后端地址：%s" % p["base_url"])
    a("- 随机种子：%s" % p["seed"])
    a("- 写操作：未启用（全部为只读接口 + 周期性重新登录）")
    a("")
    a("> 说明：本报告只记录本次运行的实际观测值，不是对任意环境的性能承诺；口径与通过线见 "
      "docs/22_性能口径与压测指南.md。")
    a("")
    a("## 1. 结果摘要")
    a("")
    a("| 指标 | 数值 |")
    a("|---|---|")
    a("| 总请求数 | %d |" % r["total"])
    a("| 成功数 | %d |" % r["success"])
    a("| 错误数 / 错误率 | %d / %.4f%% |" % (r["errors"], r["error_rate"] * 100.0))
    a("| 吞吐（成功请求/秒） | %.2f |" % r["throughput_rps"])
    lm = r["latency_ms"]
    a("| 延迟 p50 / p95 / p99（ms，仅成功请求） | %.2f / %.2f / %.2f |" % (
        lm["p50_ms"], lm["p95_ms"], lm["p99_ms"]))
    a("| 平均 / 最大延迟（ms，仅成功请求） | %.2f / %.2f |" % (lm["avg_ms"], lm["max_ms"]))
    a("| 实际运行时长 | %.2fs |" % p["duration_actual_s"])
    a("")
    a("## 2. 按接口细分")
    a("")
    a("| 接口 | 账号 | 权重 | 请求 | 成功 | 错误 | 错误率 | p50(ms) | p95(ms) | p99(ms) | 平均(ms) | 最大(ms) |")
    a("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for name, d in r["by_endpoint"].items():
        x = d["latency_ms"]
        a("| `%s` | %s | %d | %d | %d | %d | %.4f%% | %.2f | %.2f | %.2f | %.2f | %.2f |" % (
            name, d["account"], d["weight"], d["total"], d["success"], d["errors"],
            d["error_rate"] * 100.0, x["p50_ms"], x["p95_ms"], x["p99_ms"], x["avg_ms"], x["max_ms"]))
    a("")
    a("## 3. 错误分类")
    a("")
    if r["error_types"]:
        a("| 错误类型 | 次数 |")
        a("|---|---:|")
        for k, v in r["error_types"].items():
            a("| `%s` | %d |" % (k, v))
        a("")
        if r["http_status"]:
            a("- HTTP 状态分布：" + "，".join("`%s`×%d" % (k, v) for k, v in r["http_status"].items()))
        if r["biz_codes"]:
            a("- 业务码（`code != 200`）分布：" + "，".join("`%s`×%d" % (k, v) for k, v in r["biz_codes"].items()))
        if r["error_samples"]:
            a("- 错误样本（最多 10 条）：")
            for s in r["error_samples"]:
                a("  - `%s`" % s.replace("`", "'"))
    else:
        a("本次运行无错误（错误数 0）。")
    a("")
    a("## 4. 分段统计")
    a("")
    if len(r["segments"]) >= 2:
        a("| 分钟段 | 时长(s) | 请求 | 成功 | 错误 | 错误率 | 吞吐(req/s) | p50(ms) | p95(ms) | p99(ms) |")
        a("|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for s in r["segments"]:
            x = s["latency_ms"]
            a("| %d | %.1f | %d | %d | %d | %.4f%% | %.2f | %.2f | %.2f | %.2f |" % (
                s["minute"], s["duration_s"], s["total"], s["success"], s["errors"],
                s["error_rate"] * 100.0, s["throughput_rps"], x["p50_ms"], x["p95_ms"], x["p99_ms"]))
        a("")
        d = r["drift"]
        f, b = d["front"], d["back"]
        a("### 延迟漂移（后段 vs 前段）")
        a("")
        a("- 前段：分钟段 %s（共 %d 段）；后段：分钟段 %s（共 %d 段）" % (
            f["segments"], len(f["segments"]), b["segments"], len(b["segments"])))
        a("- p95：前段 %.2f ms → 后段 %.2f ms（变化 %+.2f ms）" % (
            f["latency_ms"]["p95_ms"], b["latency_ms"]["p95_ms"], d["p95_delta_ms"]))
        a("- 平均：前段 %.2f ms → 后段 %.2f ms（变化 %+.2f ms）" % (
            f["latency_ms"]["avg_ms"], b["latency_ms"]["avg_ms"], d["avg_delta_ms"]))
        a("- 吞吐：前段 %.2f req/s → 后段 %.2f req/s（变化 %+.2f req/s）" % (
            f["throughput_rps"], b["throughput_rps"], d["throughput_delta_rps"]))
        a("- 错误率：前段 %.4f%% → 后段 %.4f%%" % (f["error_rate"] * 100.0, b["error_rate"] * 100.0))
        a("- 判读：仅呈现观测差异，不自动判定通过/失败。")
    else:
        a("运行时长不足 2 分钟，仅 1 个分钟段，未计算分段漂移（soak 默认 30m 会产生逐分钟分段）。")
    a("")
    a("## 5. 环境指纹")
    a("")
    a("| 项 | 值 |")
    a("|---|---|")
    for key, label in [("env_desc", "环境描述（--env-desc）"), ("os", "OS/平台"), ("cpu_count", "CPU 逻辑核数"),
                       ("memory_total_gb", "内存总量（GB）"), ("python", "Python"),
                       ("node", "Node.js"), ("java", "JDK"), ("mysql", "MySQL 客户端"), ("docker", "Docker")]:
        v = env.get(key)
        a("| %s | %s |" % (label, "—" if v in (None, "") else v))
    a("")
    a("## 6. 参数与口径")
    a("")
    a("- 负载模型：`%s`；接口与权重见第 2 节；随机种子 `%s`（各线程基于 种子+线程号 独立选接口）。" % (
        p["profile"], p["seed"]))
    a("- 登录：预检登录账号 %s；负载中每 %.0fs 重新登录刷新令牌。登录成功会由后端写入一条 LOGIN 审计日志"
      "（认证路径固有行为）；除登录外不调用业务写接口。" % (" / ".join(p["accounts"]), p["relogin_interval_s"]))
    a("- 成功判定：HTTP 2xx 且响应 JSON `code == 200`；HTTP 非 2xx（http_error）、超时（timeout）、"
      "连接错误（conn_error）、非 JSON（bad_json）、`code != 200`（biz_code）均计为错误并分类。")
    a("- 延迟分位数：仅统计成功请求；最近秩法（与 `test/perf/bench_api.py` 的 `pct()` 口径一致）。")
    a("- 分段：按相对开始时间每 60 秒一段；前段=前 1/3 分钟段，后段=后 1/3 分钟段（至少各 1 段）。")
    a("- 预检（登录与各接口探活）不计入负载统计；产物目录含 `.gitignore`（`*`），避免报告被误提交。")
    a("- 限制：单机压测，压测客户端与被测后端可能争用 CPU；urllib 每请求新建 TCP 连接（未模拟浏览器 "
      "keep-alive）；不采集服务端 CPU/内存/JVM 堆/MySQL 连接数（请配合 docker stats / JVM / MySQL 监控外部观测）；"
      "不校验数据库实际行数（数据档为 `--data-profile` 声明值）；本版本未实现写负载与 firstscreen（首屏 FCP/LCP）。")
    lg = r["login"]
    a("- 登录统计：成功 %d 次 / 失败 %d 次%s" % (
        lg["count"], lg["errors"], ("；最近错误：" + lg["last_error"]) if lg.get("last_error") else ""))
    a("")
    return "\n".join(lines) + "\n"

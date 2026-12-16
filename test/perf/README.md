# test/perf —— 可选性能实测脚本

性能口径、参考环境与指标定义见 [docs/22_性能口径与压测指南.md](../../docs/22_性能口径与压测指南.md)（三档环境的系统性实测与统一 runner 在计划中；本目录目前提供以下脚本）。

| 脚本 | 作用 |
|---|---|
| `bench_audit_rules.py` | 巡检 14 项检查（10 条规则）在万级数据（1 万图书 / 5 万借阅）下的逐条 SQL 耗时；口径为规则 SQL 逐条耗时之和，不是 `/audit/run` 端到端时延 |
| `bench_api.py` | 单次接口响应与并发容量采样（登录 / 用户列表 / 统计聚合 / 排行 / 在借记录 / 图书关键词检索等） |
| `verify_audit_rules.py` | 巡检 14 项检查的双向验证（注入 14 类异常应全部检出、4 类合法边界应不误报），对应「14/14 检出、4/4 未误报」 |

## 用法

```powershell
$env:LIBMS_DB_PWD = "***"      # 必填：测试库口令（脚本不提供默认值）
python test/perf/bench_audit_rules.py --dry-run   # 只看计划，不建库
python test/perf/bench_audit_rules.py             # 实跑（约 1-3 分钟）
```

- `LIBMS_MYSQL` 可选，缺省从 PATH 查找 mysql；找不到会打印原因并跳过（退出码 0）。
- `bench_audit_rules.py` 会创建并 DROP 探针库 `library_all14`，只对测试库执行；结束后删除 `test/perf/_tmp`。
- `bench_api.py` 需要先起后端；其它环境变量与参数见脚本头部说明。
- 报告输出在 `test/artifacts/`（运行时生成，不入库）；请以自己本次运行生成的报告与环境信息为准。
- 已知历史参考：2026-10-24 在万级数据上巡检 14 项串行 SQL 约 925 ms（最慢 R1 98 ms）；这是单次样本、未记录测试机硬件，不构成任何环境下的承诺。

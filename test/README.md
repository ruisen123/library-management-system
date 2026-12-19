# test/ —— 回归与性能测试

> 开发与测试的完整说明（环境、最短反馈环、全量回归、常见失败、套件职责）见 [docs/18_开发与测试导览.md](../docs/18_开发与测试导览.md)。本文只列目录与入口。

## 目录

```
test/
├── run_all.py          # 统一运行器：预检 + 自动重置测试库种子 + 逐套件执行 + 汇总报告（test/artifacts/audit_*.md）
├── _common.py          # 公共工具：路径/环境探测、db_one/db_exec、种子重置与基线、test_db_guard（必须 LIBMS_TEST_DB）
├── *_test.py           # Python 黑盒套件（接口 / 边界 / 安全 / 分页 / 巡检 / 预约 / 导入导出 / 通知 / 扩展…）
├── browser/            # Playwright 浏览器测试（browser_e2e / refresh / extension / recommended / ui_consistency 等）
├── perf/               # 可选性能脚本（bench_api.py、bench_audit_rules.py、verify_audit_rules.py；压测造数/runner：seed_perf.py、run_perf.py、perf_common.py；首屏测量：firstscreen.js；统计一致性验证：stats_consistency.py；罚金写任务故障单测：test_run_perf_fines_faults.py）
├── fixtures/           # 巡检规则口径表（audit_test 逐字校对用）
├── mail/               # 邮件通道集成测试（独立后端 + 临时库 + 假 SMTP，单列）
└── artifacts/          # 运行时生成的报告/导出物（不入库；见 artifacts/README.md）
```

## 怎么跑

```bash
# 前端
cd frontend && npm run lint:check && npm run test:unit && npm run build

# 后端测试（170 项 / 25 个测试类：50 项纯逻辑 + 120 项集成；集成测试用独立库 library_db_junit，需本机 MySQL）
cd backend && mvn -B test

# 全量回归（20 套件 612 项 + 专项 4/4 65 项；需要后端连 library_db_test、前端 5173）
# Windows PowerShell：
#   $env:LIBMS_TEST_DB="library_db_test"; $env:PYTHONIOENCODING="utf-8"; python test/run_all.py --browser
LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser
```

- **回归只操作专用测试库**（`LIBMS_TEST_DB`，推荐 `library_db_test`）；未设或指向演示库 `library_db` 会被护栏拒绝。每个套件运行前自动重置种子，结束后恢复。
- `run_all.py` 的输出会打印在终端并把汇总报告写到 `test/artifacts/audit_YYYYMMDD_HHMMSS.md`（运行时生成，不入库）。
- 单个套件：`python test/run_all.py --suite e2e_full_flow --browser`；`--list` 列出全部。
- `extension_test` 会自起随机端口的临时后端 + 临时库 `library_db_exttest`，结束后自动清理；`test/artifacts/` 中的旧报告属于历史时点证据，判断当前状态请以最新一次全量运行生成的报告为准。

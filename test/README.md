# test/ —— 回归与性能测试

> 开发与测试的完整说明（环境与三库隔离、测试分层、最短反馈环、全量回归、常见失败、套件职责、CI 门禁）见 [docs/18_开发与测试导览.md](../docs/18_开发与测试导览.md)。这里只列目录与入口。

## 目录

```
test/
├── run_all.py          # 统一运行器：预检 + 自动重置测试库种子 + 逐套件执行 + 汇总报告（test/artifacts/audit_*.md）
├── ci_structure_check.py  # 静态结构检查：15 控制器 / 60 接口 / 17 页面 / 10 表 / waitForTimeout 0
├── _common.py          # 公共工具：路径/环境探测、db_one/db_exec、种子重置与基线、test_db_guard（必须 LIBMS_TEST_DB）
├── *_test.py           # Python 黑盒套件（接口 / 边界 / 安全 / 分页 / 巡检 / 预约 / 导入导出 / 通知 / 扩展…）
├── browser/            # Playwright 浏览器测试（browser_e2e / refresh / extension / recommended / ui_consistency 等）
├── perf/               # 可选性能脚本（见 perf/README.md）：seed_perf.py、run_perf.py、firstscreen.js、stats_consistency.py、bench_api.py、bench_audit_rules.py、verify_audit_rules.py、perf_common.py、test_run_perf_fines_faults.py
├── fixtures/           # 巡检规则口径表（audit_test 逐字校对用）
├── mail/               # 邮件通道集成测试（run_mail_test.py；独立后端 + 临时库 + 假 SMTP，单列 14 项）
└── artifacts/          # 运行时生成的报告/导出物（不入库；见 artifacts/README.md）
```

## 怎么跑

以下命令均在项目根目录执行（`cd frontend` / `cd backend` 用子 shell 包裹，不改变当前目录；Windows PowerShell 不识别子 shell，可按组先切换目录再执行）：

```bash
# 前端（Vitest 56 项 / 11 文件；lint 要求 0 error 0 warning）
(cd frontend && npm run lint:check && npm run test:unit && npm run build)

# 后端测试（JUnit 170 项 / 25 个测试类：50 项纯逻辑 + 120 项集成；集成测试用独立库 library_db_junit，需 MySQL 8.0 可用）
(cd backend && mvn -B test)
(cd backend && mvn -B test -Dtest='!*IntegrationTest')   # 只跑 50 项纯逻辑，不需要 MySQL

# 全量回归（--browser：20 套件 612 项 + 专项 4/4 65 项；需要后端连 library_db_test、前端 5173）
# Windows PowerShell：
#   $env:LIBMS_TEST_DB="library_db_test"; $env:PYTHONIOENCODING="utf-8"; python test/run_all.py --browser
LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser

# 静态结构检查（只读代码与 SQL，不连接数据库、不启动服务）
python test/ci_structure_check.py

# 邮件通道集成测试（单列 14 项；自起独立后端 + 临时库 library_db_mailtest + 假 SMTP，不在 run_all.py 里）
python test/mail/run_mail_test.py
```

- **回归只操作专用测试库**（`LIBMS_TEST_DB`，推荐 `library_db_test`）；未设或指向演示库 `library_db` 会被护栏拒绝。每个套件运行前自动重置种子，结束后恢复。
- **`--browser` 才会跑 5 个浏览器套件**（功能 4 套件 74 项 + UI 一致性 37 项）和浏览器专项 `browser_fix_ui`；不带 `--browser` 只跑 15 个后端套件（501 项）与 3 个 Python 专项（56 项）。
- **专项 4 套件 65 项单列统计**（`fix_verify_20261023` 35、`cover_test` 9、`gap_guard_test` 12、`browser_fix_ui` 9，最后一个需 `--browser`），不计入 20 套件 612 项主口径；失败同样会让总退出码为 1。
- 单个套件：`python test/run_all.py --suite e2e_full_flow`；浏览器套件要带 `--browser`，如 `python test/run_all.py --suite browser_e2e --browser`；`--list` 列出全部套件与期望数。
- `run_all.py` 的输出会打印在终端，并把汇总报告写到 `test/artifacts/audit_YYYYMMDD_HHMMSS.md`（运行时生成，不入库；报告头记录被测 jar 与种子 SQL 的 sha256、JDK 版本、前端源码树指纹与 Node 版本）。
- `extension_test` 会自起随机端口的临时后端 + 临时库 `library_db_exttest`，结束后自动清理；`test/artifacts/` 中的旧报告属于历史时点证据，判断当前状态请以最新一次全量运行生成的报告为准。
- 测试分层、各套件职责、常见失败与判定规则以 [docs/18_开发与测试导览.md](../docs/18_开发与测试导览.md) 为准。

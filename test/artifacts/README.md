# test/artifacts 说明

本目录是回归运行器（`test/run_all.py`）、邮件通道测试（`test/mail/run_mail_test.py`）与性能脚本（`test/perf/`）的**运行时输出目录**：每次运行会在本目录生成 `audit_YYYYMMDD_HHMMSS.md`、`mail_*.md`、`perf_<时间戳>/`、`firstscreen_<时间戳>/`、`cover_upload_*/` 以及导出/导入临时 `*.xlsx` 等报告与产物。

- **这些生成物不随仓库分发**：仓库根 `.gitignore` 已排除该目录下的运行报告与临时产物（`*.md`（本说明文件除外）、`*.json`、`*.xlsx`、`cover_upload_*/`、`screenshots/`、`perf_*/`）；`perf_<时间戳>/` 与 `firstscreen_<时间戳>/` 输出目录内还会自动写入内容为 `*` 的 `.gitignore`。本目录在仓库里只保留本说明文件。
- 运行 `python test/run_all.py --browser` 后，最新报告路径会打印在终端末尾；需要证据时请以当次运行生成的报告为准（报告头会记录被测 jar 的 sha256、种子 SQL 的 sha256、JDK 版本、前端源码树指纹与 Node 版本等）。
- 测试与全量回归说明见 [docs/18_开发与测试导览.md](../../docs/18_开发与测试导览.md)；性能口径与复跑见 [docs/22_性能口径与压测指南.md](../../docs/22_性能口径与压测指南.md)，性能脚本参数细节见 [test/perf/README.md](../perf/README.md)。
- 请勿把生成的大文件/临时导出文件提交进仓库。
- 清理本目录内的旧报告可自行按需删除（不影响代码与测试）；**不要删除本说明文件**。

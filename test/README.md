# test/ ——LibMS 审查工具集（使用说明）

> 本目录是项目的**完整审查工具链**：单一运行器 + 分层测试套件 + 共享库。
> 设计原则：**正确合理、适合本项目、审查全面**（允许为有效性重构；判定 = 退出码 0 **且** 通过数 == 注册期望数，报告自动落盘并带代码指纹）。

---

## 1. 快速开始（三步）

> **隔离约定（2026-12-16 起）**：回归只操作**专用测试库 `library_db_test`**，绝不碰开发/演示库 `library_db`。
> 后端必须以 `DB_NAME=library_db_test` 启动；run_all 的预检会用「临时探测账号 → 登录」确认 8080 后端连的正是这个测试库，连错直接退出码 2。

```bash
# ① 起环境（两个长驻进程；凭据见《从零开始运行手册》）
#    PowerShell 先设：$env:DB_NAME="library_db_test"（后端）、$env:LIBMS_TEST_DB="library_db_test"（回归）
DB_NAME=library_db_test java -jar backend/target/libms-backend-1.0.0.jar --server.port=8080   # 后端（连测试库）
cd frontend && npm run dev                                             # 前端（仅浏览器套件需要）

# ② 显式声明专用测试库（不设、或指向 library_db 时预检直接拒绝执行）
LIBMS_TEST_DB=library_db_test python test/run_all.py --browser

# ③ 查看结果：控制台汇总 + 报告文件 test/artifacts/audit_YYYYMMDD_HHMMSS.md
```

运行器退出码：`0` 全绿 / `1` 有套件失败 / `2` 环境未就绪（预检不过，看提示）。

**不再需要人工逐脚本重置种子**——运行器在每个套件前自动重置（`docs/04_数据库设计.sql` 导入到 `library_db_test`，种子脚本里写死的 `library_db` 在导入前被替换），
这是历史"顺序污染导致静默缩量"问题的根治方案。

> ⚠️ **护栏（`test/_common.py::test_db_guard`）**：必须显式设置 `LIBMS_TEST_DB=<专用测试库>`；**默认拒绝 `library_db`**（确需重置演示库要再设 `LIBMS_TEST_DB_ALLOW_MAIN=1` 双重确认）；未设或库名非法时不执行任何 DDL/DML。
> 各 Python 套件自己的直查库名也已改为读 `LIBMS_TEST_DB`（默认 `library_db_test`），不再写死 `USE library_db`。
> `extension_test.py` 更彻底：自启随机端口临时后端 + 临时库 `library_db_exttest`，跑完即删，连 `library_db_test` 都不碰。
> ⚠️ **封面专项（`test/cover_test.py`）按 `<项目根>/upload/` 验落盘**：跑回归时后端须以项目根为 cwd 启动（或以 `FILE_UPLOAD_DIR` 显式指向该目录）；一键启动从 `backend/` 起会落 `backend/upload`，该专项 2 条落盘断言会失败（2026-11-04 实测）。

## 2. 目录结构

```
test/
├── run_all.py            # ★ 统一审查运行器（唯一入口）
├── _common.py            # 共享库：路径/环境探测、db 直查、种子重置、探活、基线常量
├── _xlsx.py              # 共享库：纯标准库 xlsx 生成/读取（导入导出套件用）
├── e2e_full_flow.py      # 套件：全业务流程端到端（8 阶段 119 项，含传输层/审计/不变量）
├── smoke_test.py         # 套件：接口冒烟 + RBAC + 借还闭环 + 端点探活 + 业务规则补充（55 项）
├── smoke_test2.py        # 套件：CRUD / 并发防超借 / 赔偿 / 个人中心（33 项）
├── smoke_test3.py        # 套件：并发防超借专项（5 项）
├── api_test.py           # 套件：接口用例表（功能/权限/安全/性能，31 项）
├── boundary_test.py      # 套件：边界输入（空串/超长/异常头/分页越界/404 语义一致性，22 项）
├── security_test.py      # 套件：安全专项（日志注入/错误信息/数值边界/IDOR 越权/审计账实/JWT 伪造，25 项）
├── pagination_test.py    # 套件：分页正确性（全量vs分页集合一致 / 筛选 / 边界，9 项）
├── audit_test.py         # 套件：数据一致性巡检（报告结构/权限/只读性/口径一致/注入检出与复查归零/限流，29 项）
├── reservation_test.py   # 套件：预约排队（入口/权限/到书顺延/借阅续借联动/过期回收/审计，32 项）
├── import_export_test.py # 套件：Excel 导入模板/逐行校验/护栏 + 报表四工作表导出（30 项）
├── extension_test.py     # 套件：自助注册（含提权注入/边界）+ 续借欠费联动 + 注册限流（19 项；自启随机端口临时后端 + 临时库 library_db_exttest，测后清理）
├── fix_verify_20261023.py # 专项：10-23 修复的 9 段关键行为（35 项；run_all 单列，**不计入 612**）
├── cover_test.py           # 专项：封面接口 9 项（run_all 单列，**不计入 612**）
├── perf/                 # 可选性能实测（bench_audit_rules.py；需 LIBMS_DB_PWD，见 test/perf/README.md）
├── browser/              # 套件：浏览器端（Playwright，需 --browser）
│   ├── check_final.js    #   页面级全流程（登录/遍历/真实借还闭环，25 项）
│   ├── refresh_fix.js    #   路由刷新与重定向边界（8 项）
│   ├── extension_ui.js   #   预约页签/注册切换态/报表导出/导入弹窗与模板下载/助理按钮几何断言（21 项；U1~U4 覆盖 11 页 + 折叠态）
│   ├── recommended_ui.js #   推荐项界面（热门借阅条 / 读者额度 / 铃铛与消息中心，20 项）
│   └── fix_ui_20261023.js #  专项：修复 UI 验证（9 项；run_all 单列，**不计入 612**）
├── artifacts/            # 运行器产出的审查报告（自动生成，可清理）
│                         #   历史实测（2026-10-24 20:55）：共 206 个文件 = 102 份 audit_*.md + 81 份 xlsx + 23 份其他日志/报告；
│                         #   2026-11-04 现状与保留策略见 artifacts/README.md（12 份 audit_*.md + 7 份 mail_*.md；保留最近 10 份 audit，仍无自动化脚本）
│                         #   2026-12-16：148 个历史运行产物（screenshots/、cover_upload_*/）与 87 份未被任何文档/门禁引用的历史报告移出仓库到 .workbuddy/backup/2026-12-16-仓库瘦身/；仅保留 17 份被引用的报告（清单见 artifacts/README.md）
└── README.md             # 本文档
```

## 3. 套件清单与覆盖面（分层）

| 层 | 覆盖对象 | 套件 | 项数 |
|---|---|---|---|
| L0 | 种子基线 + 数据库不变量（10 表计数、库存自洽、在借数一致） | 各套件前置检查 + e2e 阶段 7 | 内嵌 |
| L1 | 传输层（gzip/Vary） | e2e 阶段 0 | 3 |
| L2 | 接口功能 / 权限 / 安全 / 性能 | api_test | 31 |
| L2+ | 边界输入（空串归一 / 超长 / 异常头 / 分页越界 / 404 语义一致性） | boundary_test | 22 |
| L2++ | 安全专项（日志注入 / 错误信息 / 数值边界 / IDOR 越权 / 审计账实 / JWT 伪造） | security_test | 25 |
| L2+++ | 分页正确性（全量 vs 分页集合一致 / 筛选 / 页边界） | pagination_test | 9 |
| L3 | 全业务流（docs/03 用例清单全量 + 审计留痕 26 类 + 审计粒度） | e2e_full_flow | 119 |
| L3+ | 高频链路冒烟 + 端点探活 + 业务规则补充（borrow_count 递增 / 冻结读者还书） | smoke_test | 55 |
| L4 | CRUD / 赔偿 / 个人中心 / 并发 | smoke_test2 | 33 |
| L4+ | 并发防超借专项 | smoke_test3 | 5 |
| L4++ | 数据一致性巡检（报告结构 / 规则清单 / 权限 / 只读性 / 口径一致 / 注入检出与复查归零 / 明细限流） | audit_test | 29 |
| L4+++ | 预约排队（入口 / 权限 / 到书顺延 / 借阅续借联动 / 过期回收 / 审计） | reservation_test | 32 |
| L4++++ | Excel 导入模板/逐行校验/护栏 + 报表四工作表导出（含 >1MB 上传） | import_export_test | 30 |
| L4+++++ | 自助注册（提权注入/边界）+ 续借欠费联动 + 注册限流 | extension_test | 19 |
| L4++++++ | 推荐项：热门借阅排序（降序/同分/分页/组合/非法 sort/软删排除）+ 读者额度（默认 5 / 自定义 / 过期证 / 欠费阈值 / 双线程抢额度 / DB CHECK / profile 越权） | recommended_test | 40 |
| L4+++++++ | 站内通知：扫描生成（到期/逾期/欠费）与 dedup 幂等、预约到书即时通知、已读/全部已读/越权 404、分页与 size 收敛、净零 | notification_test | 36 |
| L5 | 浏览器 UI：3 角色 / 真实借还 / 路由边界 / 预约页签 / 导出下载 / 导入弹窗 | browser/ | 25 + 8 + 21 |
| L5+ | 推荐项界面：热门条与排序、读者额度编辑→借还页联动、铃铛/消息中心/全部已读 | browser/recommended_ui.js | 20 |
| L5++ | 浏览器 UI 一致性（表头口径 / 行内中心线 / 卡片单一定义与 hover / 控件尺寸四档 / 行高唯一，17 页 × 5 类） | browser/ui_consistency.js | 37 |
| 独立 | **邮件通道集成**（假 SMTP + 独立后端 :随机端口 + 临时库）：投递成功 / 关闭通知跳过 / SMTP 不可达重试 / 恢复重投 / 主库净零 | `test/mail/run_mail_test.py` | 14（**不计入 20 套件**） |
| 专项 | 2026-10-23 系统审查修复的关键行为（登录锁定放行 / 重复在借 / 库存联动顺延 / 统计同基准 / 预约资格 / 上传错误提示 / P0 还书不再空转）与修复 UI | `test/fix_verify_20261023.py` + `test/cover_test.py` + `test/browser/fix_ui_20261023.js` | 35 + 9 + 9（**run_all 单列，不计入 612**） |


> 历史轮次（2026-10-25 23:24）：`test/artifacts/audit_20261025_232448.md` —— 19/19 套件 · 585 项 · 0 SKIP · 专项 3 套件 53 项（当时还没有 `gap_guard_test`）；报告头新增「前端指纹」（frontend/src+package-lock.json+vite.config.js 树 sha256=`2bbb7078…`，Node v24.18.0），用于防止改了 .vue 却拿旧报告当证据。门禁 F-10 已同步指向该轮报告；23:24 全量已覆盖当前前端与测试脚本。
> 2026-10-25 测试脚本也做了加固（runner 失败行门禁、api_test 性能样本判状态、audit_test 样本=5、FAB 补 y≥0、C6 断言回角色首页）；这些改动与前端下载/找书页修复均已于 2026-10-25 23:24 全量通过（**当时口径**：19/19 套件、585/585、专项 53/53、0 SKIP；现行为 20 套件 612 项、专项注册 4 套件 65 项）。
**当前基线（2026-12-09 19:46 最新一次完整回归；证据 `test/artifacts/audit_20261209_194646.md`）：20/20 套件 · 612 项 · 0 SKIP**。构成：后端 501 项（119+55+33+5+21+22+25+9+29+26+32+30+19+40+36）+ 浏览器 74 项（25+8+21+20）+ 浏览器 UI 一致性 37 项；另有邮件集成测试 14 项单独跑（`test/mail/run_mail_test.py`，不计入 612）。
>
> **专项套件口径（两个数不是同一时点，别混用）**：`run_all.py` 的 `SPECIAL_SUITES` 现注册 **4 个套件 65 项**（`fix_verify_20261023` 35 + `cover_test` 9 + `browser_fix_ui` 9 + **`gap_guard_test` 12，2026-12-10 新增**）；但**最新那份完整回归报告里只跑了前 3 个 53 项**，`gap_guard_test` 是单独验证的 12/12、尚未并入一次完整回归。下次跑全量时会同时跑满 65 项。
>
> 更早两轮（都是 2026-12-08）：`audit_20261208_215535.md` 记录 **593 项**（extension_test 因注册限流窗口耗尽跳过 19 项，报告上就是 593，不是 612）；同日晚些的 `audit_20261208_225206.md` 记录 **612 项满额、0 SKIP**。再往前的历史口径（19 套件 585 项）见 `test/artifacts/` 内的历史报告。

> **判定口径（2026-10-24 加固）**：套件 PASS = 退出码 0 **且** 通过数可解析 **且** 通过数 == 注册期望数——任一不符即 FAIL、run_all 退出码非 0（此前"期望不符"只写一句备注仍算 PASS，断言被条件分支静默跳过时门禁照样绿）。报告头含 `jar` / `docs/04` 的 sha256 与 JDK 版本；每个套件跑前除重置种子外还会按 `_common.BASELINE`（**10 表**口径）复校一次；`[FAIL]`/SKIP 行全部进报告。

> **⚠️ 「全绿」的前提与一次未披露的失败轮（2026-10-24 R3 独立审查补充）**：同日 22:18 那轮官方全量（`test/artifacts/audit_20261024_221845.md`，与 22:23 全绿轮**同一个 jar** `fd00839d…`）实为 **18/19、582 项** —— `e2e_full_flow` 的 2.9 / 2.9b / 7.6 因 `UPDATE_PROFILE` 留痕缺失失败。根因：e2e 当时仍用旧的资料手机号，撞上本轮新增的「手机号唯一性校验」（D-19）；把 e2e 手机号改成 `13900000003`（D-40）后 22:23 复跑才 19/19。→ **全绿的前提是「e2e 资料手机号不使用种子管理员号码」；回退测试数据或换种子状态会重现 18/19。** 这是测试数据依赖，不是产品缺陷，但必须随报告一起披露。

端点覆盖：60/60 全覆盖（`POST /books/cover` 由 `cover_test` 专项覆盖；第 60 个 `POST /auth/logout` 由 JUnit `AuthServiceIntegrationTest` 与前端 Vitest 覆盖）；新增注册/导入/导出/预约端点由 `extension_test`、`import_export_test`、`reservation_test` 与 `browser_extension` 覆盖，热门排序与读者额度由 `recommended_test` 覆盖，通知 5 个端点由 `notification_test` 覆盖。

> 注（2026-12-16 更新）：`extension_test` 已改为**自包含**——自己起随机端口的临时后端 + 临时库 `library_db_exttest`（种子来自 docs/04），跑完杀进程并删临时库；不再占用共享后端的注册限流窗口，因此**不再要求排在最后，也不需要在重跑全量前重启后端**。共享的 8080 后端与主库 `library_db` 不受它影响。

## 4. run_all 用法

```bash
export LIBMS_TEST_DB=library_db_test     # 必设：专用测试库（PowerShell: $env:LIBMS_TEST_DB="library_db_test"）；后端须 DB_NAME=library_db_test 启动
python test/run_all.py                  # 全部后端套件
python test/run_all.py --browser        # 追加浏览器套件（需 5173 + node + playwright）
python test/run_all.py --suite smoke_test   # 只跑单个套件（调试用）
python test/run_all.py --list           # 查看套件清单与期望项数（--list 不需要环境变量）
```

> 运行器纯标准库实现，**不依赖 shell 管道与 coreutils**；所有外部程序（mysql/python/node）
> 按"命令名 → 本机安装路径"双候选探测（见 `_common.py`）。

## 5. 环境要求与常见问题

| 依赖 | 用途 | 缺失时 |
|---|---|---|
| MySQL 8.0 客户端 | 种子重置 + DB 断言 | 预检拦截；DB 断言类脚本内部优雅 SKIP |
| `LIBMS_TEST_DB` 环境变量 | **必设**：声明允许被 DROP/重建的专用测试库（如 `library_db_test`）；默认拒绝 `library_db` | 未设置或指向 `library_db`（未设 `LIBMS_TEST_DB_ALLOW_MAIN=1`）时预检与 `reset_seed()` 直接拒绝执行 |
| 后端 8080 | 全部接口类套件（`extension_test` 用自启临时后端，不依赖它） | 预检拦截（给出启动命令提示） |
| 前端 5173 + node + playwright | 仅 `--browser` | 跳过浏览器套件并提示 |
| `LIBMS_DB_PWD` 环境变量 | 覆盖默认测试口令 | 默认 `123456`（本地测试口径） |

**常见问题**
- 某套件报 `[BASELINE FAIL]`：运行器会自动重置种子，正常不应出现；若手动单跑脚本，须先设 `LIBMS_TEST_DB=library_db_test`、并让后端以 `DB_NAME=library_db_test` 启动。
- 预检报「未显式声明测试库」或「不得指向开发/演示库 library_db」：设置 `LIBMS_TEST_DB=library_db_test` 后重跑（2026-12-16 的隔离护栏）。
- 预检报「后端 8080 未连接测试库 library_db_test」：说明 8080 上的后端连的是别的库（多半是 `library_db`）——用 `DB_NAME=library_db_test` 重启后端即可（run_all 用临时探测账号登录来判定，连错库不会误跑）。
- Java 集成测试（`cd backend && mvn test`）需要本机 MySQL 在 3306（默认 root/123456；测试库 `library_db_junit` 由测试自动创建/重置，可用 `LIBMS_JUNIT_DB_HOST/PORT/USER/PWD/NAME` 覆盖）；**不会触碰 `library_db`**。只跑纯逻辑单测用 `mvn test -Dtest='!*IntegrationTest'`。
- 浏览器套件找不到 playwright：优先使用 `test/browser/node_modules`（playwright@1.62 已固化；`%TEMP%\pwcheck` 为历史路径）；也可在 `test/browser/` 下 `npm i playwright`。
- 本机 npm shim 被安全策略拦截时，用 node 直跑 vite/eslint（构建验证不受影响）。

## 6. 扩展指南（新增套件三步）

1. **写脚本**：放 `test/` 下，推荐基于 `_common.py`（`import _common as C`）复用探活/重置/直查；
   脚本须遵守三条约定：**独立可跑**（自带基线检查）、**失败退出码非 0**、**净零副作用**（自建数据自清理）。
2. **注册**：在 `run_all.py` 的 `BACKEND_SUITES`/`BROWSER_SUITES` 加一行 `(名称, 路径, 类型, 期望项数)`。
3. **登记**：更新本 README 的套件清单与期望项数。

## 7. 设计原则备忘（与项目三类对象原则配套）

- **审查工具**：正确合理、适合本项目、审查全面——**允许重构与重新设计**，判定 = 退出码 0 且 通过数 == 注册期望数（2026-10-24 加固；期望不符不再只写备注，见 §3 末"判定口径"）。
- **测试数据**：种子日期一律用 `CURDATE()±N` 相对表达（防时间漂移）；断言前先探测真实行为（防假失败）。
- **判据纪律**：断言走"精确码 + 语义条件"（拒绝恒真/宽容/空集合恒真）；DB 类断言以账实一致为准。
- **DB 断言口径（第二十一轮沉淀）**：涉及逻辑删除表的"清理核对/计数"断言**必须显式加 `deleted=0`**——删除接口为逻辑删除、行仍在表内；security_test 4.1 曾因漏此条件出现"删除成功但计数恒为 1"的假失败，排查链：DELETE 200 → 直查残留 → 发现 deleted=1 行被计入。
- **调试可见性**：套件内临时调试打印会被运行器的 tail 截断——定位套件问题时直接 `python test/<suite>.py` 单跑查看完整输出。

## 8. 可选性能实测（test/perf/）

- `python test/perf/bench_audit_rules.py --dry-run` 只看计划；实跑需先设 `LIBMS_DB_PWD`，会创建并 DROP 探针库 `library_all14`。
- `python test/perf/verify_audit_rules.py --dry-run` 看双向验证计划；实跑建/删探针库 `library_audit_probe2`，覆盖「14/14 检出、4/4 未误报」。
- 用于复现「巡检 14 项检查：最慢 134 ms、串行合计约 1.06 s」（2026-10-20 复测，原始两次数据见 `test/artifacts/bench_audit_rules_20261020.md`）；最终代码 2026-10-24 复测 98 ms / 925 ms（`test/artifacts/bench_audit_rules_20261024.md`）；口径是规则 SQL 逐条耗时之和，不是 `/audit/run` 端到端时延。
- `LIBMS_MYSQL` 可选；找不到 mysql 或未设口令时脚本打印原因并跳过（退出码 0），不硬编码路径/口令。

---

*维护记录：2026-09-12 第十八轮建立（run_all + _common + browser 迁入）；上一代工具（8 个独立脚本）已全部纳入统一运行器编排。*

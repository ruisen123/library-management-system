# test/perf —— 性能工具（造数 / 压测 / 巡检规则实测）

性能口径、参考环境与指标定义见 [docs/22_性能口径与压测指南.md](../../docs/22_性能口径与压测指南.md)（现行结论见其 §1，2026-12-17 起的历史各轮实测见其 §8；本目录提供可复跑的工具，不承诺任意环境下的性能数字）。2026-12-21 已对当前版本 v1.1.7 复测 `--writes` / `--writes-fines` 的短时与 30 分钟浸泡（含 Docker 三档；开发机罚金/赔偿两轮未达严格漂移线），现行数字与原始记录指针见 docs/22 §1.1、§8 末。以下命令默认在项目根目录执行。

| 脚本 | 作用 |
|---|---|
| `seed_perf.py` | 压测造数：M/L 数据档批量写入专用库 `library_db_perf`（强制 `_perf` 护栏，不碰 `library_db` / `library_db_test`） |
| `run_perf.py` | 统一压测 runner：默认只读接口持续并发负载（`light` / `medium` / `soak`），可选 `--writes` 混入两种写子任务——「借书→续借→还书」（权重 12）与「预约→取消」（权重 8），或 `--writes-fines`（与 `--writes` 互斥）混入罚金/赔偿写子任务——「借书→赔偿登记→罚金缴款→补回库存」（权重 20），读:写均为 80:20；输出 `summary.json` + `summary.md`（环境指纹、吞吐、错误率、p50/p95/p99、soak 分段漂移）；首屏测量见独立脚本 `firstscreen.js`（§4） |
| `firstscreen.js` | 首屏 FCP/LCP 测量（headless Chromium，冷/热缓存分开采样，输出 `summary.json` + `summary.md`；独立脚本，不经 `run_perf.py`） |
| `firstscreen_loggedin.js` | 登录后常规页首屏补测（管理员数据总览 `/dashboard`、读者找书页 `/book-search`；headless Chromium，冷/热缓存分开采样，额外测“数据就绪”`data_ready_ms`；独立脚本，不经 `run_perf.py`） |
| `bench_audit_rules.py` | 巡检 14 项检查（10 条规则）在万级数据（1 万图书 / 5 万借阅）下的逐条 SQL 耗时；口径为规则 SQL 逐条耗时之和，不是 `/audit/run` 端到端时延 |
| `bench_api.py` | 单次接口响应与并发容量采样（登录 / 用户列表 / 统计聚合 / 排行 / 在借记录 / 图书关键词检索等） |
| `verify_audit_rules.py` | 巡检 14 项检查的双向验证（注入 14 类异常应全部检出、4 类合法边界应不误报），对应「14/14 检出、4/4 未误报」 |
| `stats_consistency.py` | 统计一致性黑盒验证：对比 `/stats/overview`、`/stats/trend`、`/borrow-records` 与数据库实际值；可选 `--external-check` 直接 SQL 变更后验证统计接口在限定时间内收敛（§5） |
| `test_run_perf_fines_faults.py` | `run_perf.py --writes-fines` 写子任务 `run_fines_cycle` 的故障分支单测（mock 后端，不联网/不写库；标准库 `unittest`，6 个用例；专项单测，不注册进 `run_all.py`、不改变 20 套件 612 项口径）：`python test/perf/test_run_perf_fines_faults.py` |
| `perf_common.py` | 上述脚本共用的标准库小工具（项目根定位、分位数/延迟统计、时长解析、环境指纹、结果汇总与报告渲染） |

## 环境变量

| 变量 | 说明 |
|---|---|
| `LIBMS_DB_PWD` | **造数及 §3 基准/验证脚本必填**（`seed_perf.py`、`bench_audit_rules.py`、`bench_api.py`、`verify_audit_rules.py`）：MySQL root 口令，脚本不提供默认值；`stats_consistency.py` 沿用 `test/_common.py` 的默认口令 `123456`（生产/远程请显式设置） |
| `LIBMS_MYSQL` | 可选：mysql 客户端路径；缺省从 PATH 查找 |

`run_perf.py` 不直连数据库，也没有库名护栏：它只通过 `--base-url` 把负载打到后端所连的库，`--writes` / `--writes-fines` 会真实写库，运行前请确认后端连接的是专用 perf 库（`library_db_perf`）。`firstscreen.js` 不访问数据库。`firstscreen_loggedin.js` 会调用后端 `/auth/login`（`admin` 与 `perf_reader_0001`，口令 `123456`）取令牌，再只读 GET 页面；仍须确认后端连接的是专用 perf 库（`library_db_perf`，至少完成 M 档造数）。

## 1. 压测造数：`seed_perf.py`

只写专用库 `library_db_perf`（默认），造数后可让后端连它启动：`DB_NAME=library_db_perf`。

| 档位 | 规模目标（最终表行数） |
|---|---|
| `M`（默认） | 5,000 图书 / 2,000 读者 / 50,000 借阅记录 / 200,000 operation_log |
| `L` | 20,000 图书 / 5,000 读者 / 100,000 借阅记录 / 500,000 operation_log |
| `S` | 演示种子无需造数：直接使用 `docs/04_数据库设计.sql`（6 书 / 6 用户 / 8 借阅 / 3 操作日志；预约与通知为空） |

```powershell
$env:LIBMS_DB_PWD = "***"                          # 必填；口令不硬编码
python test/perf/seed_perf.py --profile M --dry-run   # 只看计划（不写库，不需要口令）
python test/perf/seed_perf.py --profile M             # 实跑：先 DROP/CREATE library_db_perf 再重建
python test/perf/seed_perf.py --profile L
```

- **护栏**：`--db` 默认 `library_db_perf`，**必须以 `_perf` 结尾**（只允许字母/数字/下划线），显式拒绝 `library_db` / `library_db_test`；违反护栏直接退出码 2。
- **做法**：`DROP DATABASE IF EXISTS library_db_perf` → `CREATE DATABASE` → 导入 `docs/04_数据库设计.sql` 的建表/索引/CHECK/种子（去掉 `CREATE DATABASE` / `USE` 行）→ 用纯 SQL 数字交叉连接批量插入读者/图书/借阅记录/操作日志 → 重算 `book.stock`、`sys_user.borrowed_count`、`book.borrow_count` 保持数据自洽 → 打印 10 张表实际行数并校验 M/L 目标（不符则退出码 1）。
- **可重复**：每次先重建 `library_db_perf`，结果与次数无关；只操作这一个 `_perf` 库。
- **生成账号**：读者 `perf_reader_0001..`（密码 `123456`，与种子同 BCrypt 密文；证号 `PR00000001..`）；生成图书书名均含「性能测试」，ISBN 为 `9787` + 9 位序号（与种子不冲突）。
- **失败处理**：未设 `LIBMS_DB_PWD`、找不到 `mysql`、SQL 失败或行数不符均打印原因并以非 0 退出。

## 2. 统一压测：`run_perf.py`

前置：后端已启动（默认 `--base-url http://127.0.0.1:8080`，**不要用前端端口 5173/8088/9088**）；数据档按需准备（S=docs/04 种子；M/L=`seed_perf.py`）。

```powershell
python test/perf/run_perf.py --profile light --env-desc "2C4G 本地" --data-profile M
python test/perf/run_perf.py --profile medium --concurrency 40 --duration 60s --data-profile M
python test/perf/run_perf.py --profile soak --duration 30m --env-desc "2C2G (Docker 限额模拟)" --data-profile M
python test/perf/run_perf.py --profile light --dry-run    # 只打印计划，不联网/不写文件
python test/perf/run_perf.py --profile medium --writes --data-profile M   # 混入借还续/预约取消写负载（读:写 80:20），仅限专用库
python test/perf/run_perf.py --profile medium --writes-fines --data-profile M   # 混入罚金/赔偿写负载（读:写 80:20，与 --writes 互斥），仅限专用库
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `--profile` | `light` | `light`（30s / 8 并发）、`medium`（60s / 40 并发）、`soak`（30m / 20 并发）；`firstscreen` 首屏测量请用独立脚本 `firstscreen.js`（见 §4），`run_perf.py --profile firstscreen` 仍退出码 2 并提示，不产出占位数字 |
| `--base-url` | `http://127.0.0.1:8080` | 后端地址；端口为 5173/8088/9088 时打印警告 |
| `--duration` | 随 profile | 如 `30s` / `5m` / `1h` / `90`（无单位=秒）；soak 默认 `30m` |
| `--concurrency` | 随 profile | 并发线程数（light=8 / medium=40 / soak=20） |
| `--env-desc` | 空 | 环境描述（如 `2C2G (Docker 限额模拟)`），写入报告 |
| `--out` | `<项目根>/test/artifacts/perf_<YYYYMMDD_HHMMSS>/` | 输出目录（相对路径按当前目录解析） |
| `--data-profile` | 未声明 | `S` / `M` / `L`，仅写入报告声明数据档；**不校验数据库实际行数** |
| `--seed` | `20261217` | 随机种子（接口选择可复现） |
| `--relogin-interval` | `60` | 周期重新登录间隔（秒） |
| `--writes` | 关 | 启用写负载：读:写 = 80:20，两种写子任务——「借书→续借→还书」（权重 12，librarian01；借书成功才续借，无论续借成败都还书）与「预约→取消」（权重 8，`perf_reader_*` 读者本人 token；预约成功才取消）；需要 `seed_perf.py --profile M/L` 产物（perf 读者 + 可借的「性能测试」图书）；会写 `operation_log` / `borrow_record` / `reservation`（`notification` 仅在触发顺延、队首 WAITING 提升为 READY 时写入），**仅用于专用库 `library_db_perf` / `*_perf`**；与 `--writes-fines` 互斥（同时出现打印中文错误并以退出码 2 结束） |
| `--writes-fines` | 关 | 启用罚金/赔偿写负载（与 `--writes` 互斥）：读:写 = 80:20，写子任务 C「借书→赔偿登记→罚金缴款→补回库存」权重 20（全部请求用 librarian01；每轮先结算该读者残留未缴罚金，再 `POST /borrow` → `POST /fines/compensate`（1.00 元、type=2 破损赔偿）→ `GET /fines` 定位 borrowId 匹配的罚金 id → `PUT /fines/{id}/pay` → `GET /books/{id}` 取详情 → `PUT /books/{id}` 使 `totalStock` 与 `stock` 同 +1 补回库存；失败重试与补偿语义见下）；需要 `seed_perf.py --profile M/L` 产物（perf 读者 + 可借的「性能测试」图书；借书池 page=1、预约池 page=2、赔偿池 page=3 三池互不相交）；会写 `operation_log` / `borrow_record` / `fine_record` / `notification`，**仅用于专用库 `library_db_perf` / `*_perf`** |
| `--dry-run` | — | 只打印负载计划（URL/并发/时长/输出路径）后退出 0，不发请求、不写文件 |

**负载与口径**

- **只读（默认）**：5 个只读 GET 接口按权重随机选择——`/books?page=1&size=10`（30）、`/books?page=1&size=10&keyword=性能测试`（15）、`/borrow-records?page=1&size=10`（25）、`/stats/overview`（15）、`/stats/trend`（15）；账号 `librarian01` 用于图书/借阅记录，`admin` 用于统计（与 `bench_api.py` 的角色口径一致）。
- **写负载（`--writes`，默认关）**：默认不调用任何业务写接口；加 `--writes` 后读:写 = 80:20（读接口权重等比缩放到 24/12/20/12/12 合计 80，另加两个写子任务合计权重 20）：
  - **借→续借→还（权重 12，librarian01）**：`POST /borrow` 成功后 `POST /renew {"recordId"}`，**无论续借成败都** `POST /return {"recordId"}` 同一记录（读者在借数回到原值，`book.borrow_count` 累计 +1、`operation_log` 增长）。
  - **预约→取消（权重 8，`perf_reader_*` 读者本人 token）**：`POST /reservations {"bookId"}` 成功后 `DELETE /reservations/{id}` 同一预约（`reservation` 新增一条已取消记录、`operation_log` 的 RESERVE/RESERVE_CANCEL 增长；站内通知仅在触发顺延、队首 WAITING 提升为 READY 时产生——本负载的预约书池为 `onlyStock=true` 且每 worker 独占一本，通常不产生排队与通知）。每 worker 固定 1 本预约专用图书取 `/books?page=2&size=200&keyword=性能测试&onlyStock=true`（默认按 id 倒序，与借书池 page=1 不相交，运行时还会校验两池交集为空）；预约失败（业务码/HTTP/超时）不取消不重试；预约 code=200 缺 `data.id` 记 `write_bad_response`；取消失败重试 1 次补偿，仍失败记 `write_compensation_failed`（两次失败均计入 `DELETE /reservations/{id}`）。
  - **预检**：筛 `status=1 && borrowLimit>0 && borrowedCount<borrowLimit` 的 `perf_reader_*`，每 worker 固定 1 个（避免撞额度），并逐个登录读者本人账号；做 1 次真实「借→续借→还」探针与 1 次真实「预约→取消」探针（不计入统计，会写库；失败退出 2）。借书失败只记错误、不续借不还书；续借失败不重试、记 `POST /renew` 错误后继续还书；还书失败重试 1 次，仍失败记 `write_compensation_failed`。**仅限专用库**。
- **罚金/赔偿写负载（`--writes-fines`，默认关，与 `--writes` 互斥）**：读:写 = 80:20（读接口权重同样缩放到 24/12/20/12/12 合计 80，写负载只含子任务 C 权重 20，不跑借还续/预约取消）。每 worker 固定 1 个可借 `perf_reader_*` 读者（librarian01 代办，不登录读者令牌）并独占 1 本赔偿专用图书（`/books?page=3&size=200&keyword=性能测试&onlyStock=true` 前 `concurrency` 本；借书池 page=1、预约池 page=2、赔偿池 page=3 三池互不相交，预检校验任意两池交集为空）。每轮：
  1. **先结算该读者名下未缴罚金**：`GET /fines?page=1&size=50&status=1&userId={id}` 的 `data.records` 按 id 升序逐条 `PUT /fines/{id}/pay`；单条首次失败按原错误类型记一次并重试 1 次（重新取令牌），仍失败记 `write_compensation_failed` 并结束本轮（不再借书）；全部缴清（或列表为空）后才继续（默认 `max_unpaid=0` 有未缴即禁借）。
  2. `POST /borrow {"userId","bookId"}`：成功且 `data.id` 为整数才继续；失败或 code=200 缺 `data.id`（`write_bad_response`）结束本轮。
  3. `POST /fines/compensate {"recordId","amount": 1.00, "type": 2, "remark": "性能测试赔偿"}`：失败时以 `POST /return {"recordId"}` 退回仍在借的记录（恢复库存与在借数），还书首次失败重试 1 次，仍失败记 `write_compensation_failed`（记在触发补偿的端点 `POST /fines/compensate` 下）并结束本轮。
  4. `GET /fines?page=1&size=50&status=1&userId={id}` 找 `borrowId == recordId` 的记录、取 id 最大者为罚金 id；GET 失败（按原错误类型记辅助 GET 失败）或找不到匹配（`write_bad_response`，detail 带 recordId）时**不结束本轮**——记录真实失败、跳过步骤 5 缴款、继续步骤 6 补库存（借阅记录已是 COMPENSATED），最后返回失败；未缴罚金留待下一轮步骤 1 结算。
  5. `PUT /fines/{id}/pay`（无 body）：仅步骤 4 定位成功时执行；首次失败按原错误类型记一次并重试 1 次（重新取令牌），仍失败记 `write_compensation_failed`；**无论缴款成败都继续**步骤 6。
  6. `GET /books/{id}` 取最新详情 → `PUT /books/{id}`（Body 为 BookDTO 的 12 个字段，`totalStock` 与 `stock` 同 +1、其余原样回填）：`BookServiceImpl.update` 校验 `totalStock - stock == 在借+已赔偿数`，本子任务每轮借出（stock−1）→ 赔偿（库存不回补、已赔偿 +1）→ `totalStock` 与 `stock` 同 +1，差值同步 +1、账目守恒，`stock` 回到借前值可无限循环。PUT 首次失败重新 `GET /books/{id}` 取最新详情后再 PUT 重试 1 次，仍失败按真实 PUT 记 `write_compensation_failed` 并提示需人工补库存或重建 perf 库；GET 失败（首次或 PUT 重试前）只记辅助 GET 失败（不虚增 `PUT /books/{id}` 计数）并返回失败、提示 `book.stock/totalStock` 未回补需人工补库存或重建 perf 库。
  - 注：`GET /fines` 固定 `size=50`，正常单轮场景（每轮开头结算该读者残留未缴罚金）足够；若缴款持续失败累计 >50 条未缴，最早罚金可能长期排在 50 条外（极端异常路径，仅注明）。
  - **预检**：5 个只读接口探活通过后，解析可借 perf 读者与赔偿书池（page=3，不足 `concurrency` 本退出 2），校验 page=1 / page=2 / page=3 三池互不相交，并做 1 次真实 C 周期探针（worker0 读者 + 赔偿池第 1 本，走与负载相同的函数、不计入统计；真实写库 1 轮：1 条 COMPENSATED 借阅、1 条已缴罚金（type=2）、1 条 FINE_UNPAID 站内通知、BORROW/COMPENSATE/PAY/BOOK_UPDATE 操作日志，`book.totalStock` +1、`stock` 回借前值）；失败退出 2 并提示可能残留的记录与建议重建 perf 库。**仅限专用库**。
- **登录**：预检登录 `admin` / `librarian01`（口令 `123456`，与 `docs/04` 种子一致；改过口令需改脚本 `ACCOUNTS`）；负载中每 60s 重新登录刷新令牌。登录成功会由后端写一条 `LOGIN` 审计日志，属认证路径固有行为。
- **预检**：先登录再逐个接口探活（预检请求不计入统计）；连不上/超时/返回非 JSON/登录失败都会快速给出明确中文错误并以退出码 2 结束，不无限重试。
- **成功判定**：HTTP 2xx 且响应 JSON `code == 200`；HTTP 非 2xx（`http_error`）、超时（`timeout`）、连接错误（`conn_error`）、非 JSON（`bad_json`）、`code != 200`（`biz_code`）、其他（`other_error`）均计为错误并分类，同时记录 HTTP 状态与业务码分布。
- **延迟统计**：p50 / p95 / p99 / 平均 / 最大（ms），**仅统计成功请求**；分位数用最近秩法（与 `bench_api.py` 的 `pct()` 口径一致）。
- **分段与漂移**：按相对开始时间每 60 秒一段（soak 默认 30 段）；前段=前 1/3 分钟段，后段=后 1/3 分钟段（至少各 1 段），输出 p95/平均/吞吐/错误率变化。仅呈现观测差异，不自动判定通过/失败。
- **环境指纹**：OS/平台、CPU 逻辑核数、内存总量、Python、Node.js、JDK、MySQL 客户端、Docker 版本（尽力而为，探测失败留空不致命）；另记录 profile、并发、时长、起止时间、随机种子、`--env-desc`、数据档声明。

**输出**

- `summary.json`：结构化结果（`env` / `params` / `result`，含 `by_endpoint`、`segments`、`drift`、`error_types`、`http_status`、`biz_codes`、`login` 等）。
- 写模式：`params.writes_enabled=true`、`params.write_ratio` / `write_mode` / `write_steps` / `write_borrow_cycle_weight`(12) / `write_reserve_cycle_weight`(8) / `write_reserve_account` 等字段；`by_endpoint` 与 `params.endpoints` 含 5 个写端点：`POST /borrow`、`POST /renew`、`POST /return`、`POST /reservations`、`DELETE /reservations/{id}`（展示权重各 4，合计 20，仅用于报告）；`summary.md` 的「写操作」一行文案会相应变化。
- 罚金/赔偿写模式：`params` 额外含 `writes_fines_enabled=true`、`write_fines_cycle_weight`(20)、`write_ratio` / `write_mode` / `write_steps`（`POST /borrow`、`POST /fines/compensate`、`PUT /fines/{id}/pay`、`PUT /books/{id}`）/ `write_fines_account`(`librarian01`) / `write_fines_reader_count` / `write_fines_book_pool_size` / `write_fines_fine_amount`(1.0) / `write_fines_fine_type`(2) / `write_fines_preflight_probe`(true) / `write_fines_book_page`(3)；`by_endpoint` 与 `params.endpoints` 含 5 个读接口、4 个写端点（展示权重各 5 合计 20）与 2 个辅助只读端点 `GET /fines?page=1&size=50&status=1&userId={id}`、`GET /books/{id}`（展示权重 0，仅按端点计入成功/失败/延迟，不参与任务选择）；`summary.md` 的「写操作」一行文案会相应变化（副作用：每轮新增 COMPENSATED 借阅 1 条、已缴罚金 1 条（type=2）、FINE_UNPAID 通知 1 条、操作日志若干，`book.totalStock` 每轮 +1、`stock` 回原值，读者 `borrowed_count` 净 0）。
- `summary.md`：人读摘要（结果摘要 / 按接口细分 / 错误分类 / 分段统计与漂移 / 环境指纹 / 参数与口径）。
- 终端打印关键指标与两个报告路径；输出目录自动写入 `.gitignore`（内容 `*`），避免报告被误提交（`test/artifacts/` 为运行时产物）。
- 预检与周期性登录不计入负载统计；`--dry-run` 不创建目录、不联网、不访问数据库。

**限制（如实披露）**

- 单机压测：压测客户端与被测后端可能争用同一台机器的 CPU/内存。
- 使用标准库 `urllib`，每个请求新建 TCP 连接（未模拟浏览器 keep-alive）；吞吐为客户端观测口径。
- 不采集服务端 CPU / 内存 / JVM 堆 / MySQL 连接数，请配合 `docker stats`、JVM 与 MySQL 监控外部观测。
- 不校验数据库实际行数：数据档由 `--data-profile` 声明，行数请用 `seed_perf.py` 输出或 SQL 自查。
- `run_perf.py` 不含首屏测量：首屏 FCP/LCP 由独立脚本 `test/perf/firstscreen.js` 测量（见 §4；`--profile firstscreen` 仍退出码 2 并提示）；首屏口径与现行读数见 `docs/22` §1 与 §3/§4。
- 写负载覆盖「借书→续借→还书」与「预约→取消」（`--writes`）以及「借书→赔偿登记→罚金缴款→补回库存」（`--writes-fines`；与 `--writes` 互斥，需覆盖两类时分别运行两次）；`--writes` / `--writes-fines` 会真实写库，仅对 `library_db_perf` 等专用库使用。
- Docker 限额模拟在外部做（compose 的 `cpus`/`mem_limit` 或 `docker update`），并用 `--env-desc` 标注「模拟档」。

## 3. 原有脚本（`bench_audit_rules.py` / `bench_api.py` / `verify_audit_rules.py`）

```powershell
$env:LIBMS_DB_PWD = "***"      # 必填：测试库口令（脚本不提供默认值）
python test/perf/bench_audit_rules.py --dry-run   # 只看计划，不建库
python test/perf/bench_audit_rules.py             # 实跑（约 1-3 分钟，视机器而定）
```

- `bench_audit_rules.py` 会创建并 DROP 探针库 `library_all14`，只对测试库执行；结束后删除 `test/perf/_tmp`。
- `bench_api.py` 需要先起后端，其他环境变量与参数见脚本头部说明。**注意**：它直接向 `library_db` 灌入万级数据（1 万图书 + 5 万借阅记录）；清理调用的 `reset_seed()` 要求显式设置 `LIBMS_TEST_DB`（重置 `library_db` 还需 `LIBMS_TEST_DB_ALLOW_MAIN=1`），否则会被护栏拒绝或重置到其他库，而脚本不检查其返回值仍继续执行，万级数据可能留在演示库。除非明确要复跑旧口径，否则不要运行，更不要对重要数据运行。
- `verify_audit_rules.py` 用法见脚本头部说明与 `docs/22` §5.1；它会创建并 DROP 探针库 `library_audit_probe2`，只应对测试库执行。
- 报告输出在 `test/artifacts/`（运行时生成，不入库）；请以自己本次运行生成的报告与环境信息为准。
- 已知历史参考：2026-10-24 在万级数据上巡检 14 项串行 SQL 约 925 ms（最慢 R1 98 ms）；这是单次样本、未记录测试机硬件，不构成任何环境下的承诺。

## 4. 首屏测量：`firstscreen.js`

独立脚本（不接进 `run_perf.py`）：用 headless Chromium 测量生产构建页面的首屏指标，冷/热缓存分开采样，输出 `summary.json` + `summary.md`；首屏口径与现行读数见 `docs/22` §1 与 §3/§4。前置：前端已 `npm run build`，产物经静态服务器 / `vite preview` / Nginx 提供（默认 `http://127.0.0.1:4173/`；**不测开发服务器 5173**）；Playwright 使用项目既有依赖 `test/browser/node_modules/playwright`。

```powershell
node test/perf/firstscreen.js --url http://127.0.0.1:4173/ --runs 5
node test/perf/firstscreen.js --help
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `--url` | `http://127.0.0.1:4173/` | 被测页面地址（http/https） |
| `--runs` | `5` | 每种缓存口径的采样次数（正整数） |
| `--out` | `<项目根>/test/artifacts/firstscreen_<YYYYMMDD_HHMMSS>/` | 输出目录（自动创建并写 `.gitignore`，内容 `*`） |
| `--help` | — | 打印用法后退出 0（不启动浏览器） |

**口径**

- **冷缓存（cold）**：每个样本使用全新的 browser context（无缓存、无 service worker），`page.goto(url, { waitUntil: 'load' })`。
- **热缓存（warm）**：同一 context 首次加载预热（不计入统计），随后 N 次 `page.reload({ waitUntil: 'load' })`。
- **FCP**：`performance.getEntriesByType('paint')` 中 `first-contentful-paint` 的 `startTime`（ms）。
- **LCP**：`page.addInitScript` 注入 `PerformanceObserver({ type: 'largest-contentful-paint', buffered: true })` 记录最新值到 `window.__libmsLcp`；load 后等待稳定（1 秒内不再变化，最长 6 秒上限），拿不到为 `null`，不造数。
- **TTFB / DOMContentLoaded / load**：`performance.getEntriesByType('navigation')[0]` 的 `responseStart` / `domContentLoadedEventEnd` / `loadEventEnd`（ms）。
- 每个样本记录 `fcp_ms`、`lcp_ms`、`ttfb_ms`、`domcontentloaded_ms`、`load_ms`、`ok`、`error`（另含 `lcp_element`、console/page error 计数）；单个样本失败记 `ok:false` 并继续其它样本，`goto`/`reload` 失败直接中文报错并以非 0 退出（不自动重试）。

**输出与退出码**

- `summary.json`：`tool` / `version` / `generated_at` / `url` / `runs` / `chromium_version` / `headless` / `metrics`（cold、warm 各自的 `total_samples`、`valid_samples` 与各指标 `n` / `median` / `max`）/ `samples`（逐样本原始值）/ `notes`。
- `summary.md`：人读报告（头信息、冷/热两张中位数/最大值表、口径与限制、样本明细）。
- 终端打印冷/热各指标中位数与报告路径；缺值（`null`）不参与统计，报告中给出各指标有效样本数。
- 退出码：`0` 成功；`1` 数据不足（某口径零有效样本，或 FCP/LCP 等指标在两种口径下均未采到有效值）；`2` 参数错误、Playwright/Chromium 启动失败或页面导航失败。

**限制（如实披露）**

- headless Chromium 的 LCP 与真实 Chrome/Edge 可能有差异。
- 未做网络节流/低端设备模拟。
- 测量的是「生产构建 + 静态服务」的首屏（不测开发服务器 5173）。
- 样本数少时中位数只代表本次测量；无环境档位含义。

### 4.1 登录后常规页首屏：`firstscreen_loggedin.js`

2026-12-20 晚结构修订时新增，用于补齐“代表性页面在指定测试环境下的首屏及主要数据加载时间”的代表页证据。测量管理员数据总览 `/dashboard`（`admin`）与读者找书 `/book-search`（`perf_reader_0001`），每个页面冷/热缓存各采样 N 次，输出 `summary.json` + `summary.md`。本次实测结果与口径见 `docs/22` §1.1 与 `docs/24` §4。

**前置**

- 后端已连接专用压测库 `library_db_perf`（M 档造数：约 5,060 册图书、1,938 个用户、约 5 万条借阅；`test/perf/seed_perf.py --profile M` 造数，演示口令 `123456`），监听 `--api-url`（默认 `http://127.0.0.1:8080`）。
- 前端已 `npm run build`，`frontend/dist` 经静态服务器提供且把 `/api` 与 `/upload` 代理到后端（`--base-url` 默认 `http://127.0.0.1:4173`；不测开发服务器 5173，也不用带 HMR/WS 的 dev 服务）。
- Playwright 复用项目既有依赖 `test/browser/node_modules/playwright`；脚本只读页面，不写业务数据，但 `/auth/login` 会按后端既有逻辑写 `LOGIN` 操作日志。

```powershell
node test/perf/firstscreen_loggedin.js --runs 5
node test/perf/firstscreen_loggedin.js --base-url http://127.0.0.1:4173 --api-url http://127.0.0.1:8080 --runs 5 --out test/artifacts/firstscreen_loggedin_manual
node test/perf/firstscreen_loggedin.js --help
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `--base-url` | `http://127.0.0.1:4173` | 前端静态服务地址（生产构建） |
| `--api-url` | `http://127.0.0.1:8080` | 后端地址（仅用于 `/auth/login` 取令牌；页面接口走前端 `/api` 代理） |
| `--runs` | `5` | 每个页面、每种缓存口径的采样次数（正整数） |
| `--out` | `<项目根>/test/artifacts/firstscreen_loggedin_<YYYYMMDD_HHMMSS>/` | 输出目录（自动创建） |
| `--password` | `123456` | 压测种子账号口令（`admin` 与 `perf_reader_0001`） |
| `--help`, `-h` | — | 打印用法后退出 0（不启动浏览器） |

**口径**

- 登录：脚本分别用 `admin` 与 `perf_reader_0001` 调 `/auth/login`，用 `context.addInitScript` 把 `token` 与 `user` 写入 `localStorage`；不通过登录表单操作。每个样本不重复登录。
- 冷缓存：每个样本全新 `browser context`（`serviceWorkers: 'block'`，无 HTTP 缓存）；热缓存：同一 `context` 首次加载预热（不计入）后在计数循环中 `page.goto` 重新加载。
- `fcp_ms` / `lcp_ms` / `ttfb_ms` / `domcontentloaded_ms` / `load_ms` 的采集口径同 `firstscreen.js`（LCP 由 `PerformanceObserver` 记录，load 后等稳定 1 s，最长 6 s）。
- `data_ready_ms`：从导航开始到主数据区渲染完成时的 `performance.now()`。数据总览要求 5 张 `.stat-card` 的数值均非空、`.dashboard-page > .el-loading-mask` 消失（`/stats/overview`、`trend`、`pie`、`top` 返回且图表渲染）；找书页要求首屏出现 `[data-testid="book-card"]` 且 `.booksearch-page > .el-loading-mask` 消失（`GET /books` 第一页返回并渲染）。
- 视口固定 1440×900；每个样本记录 `console_errors` 与 `page_errors`（本次实测全部为 0）。

**限制**

- 只覆盖登录入口页（由 `firstscreen.js` 单独测）之外的这两个代表页，不代表全部 17 个路由页面；
- headless Chromium 不等同真实 Chrome/Edge；开发机开发环境不等同真实低配云主机，未做网络节流；
- 仅做只读首屏测量；后端的统计数据由写穿计数读取，页面响应仍依赖数据库查询与网络/代理环境。

## 5. 统计一致性验证：`stats_consistency.py`

独立黑盒验证工具（仅标准库，复用 `test/_common.py` 的 mysql 客户端探测与账号参数）：只看 HTTP 接口返回与数据库实际值，不依赖后端内部实现（如进程内计数器/缓存），用于确认统计接口口径与 `borrow_record` 事实一致。

**依赖**

- 后端已在运行（默认 `--base-url http://127.0.0.1:8080`，且**连接的正是 `--db` 指定的专用库**；已知前端端口 5173/8088/9088 会被拒绝，退出码 2）；
- 专用 `*_perf` / `*_test` 数据库（默认 `library_db_perf`，可用 `seed_perf.py` 造数或 `docs/04_数据库设计.sql` 建库）；`--db` 必须以 `_perf` 或 `_test` 结尾，明确拒绝 `library_db`（`--db` 护栏违反时退出码 2）；
- MySQL 客户端按 `test/_common.py` 现有方式探测；口令取环境变量 `LIBMS_DB_PWD`（本工具沿用 `_common` 的默认口令 `123456`；生产/远程请显式设置），主机/端口可用 `LIBMS_DB_HOST` / `LIBMS_DB_PORT` 覆盖；登录账号 `admin` / `librarian01`（口令 `123456`，与 `docs/04` 种子一致）；
- 仅标准库（`urllib` 绕过系统代理直连后端）；
- **库名护栏只保护直连 SQL**：登录请求会写入 `--base-url` 所指向后端连接的库（`operation_log` 两条 LOGIN 记录），运行前必须确认后端连接的库就是 `--db`。

**命令**

```powershell
python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf
python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check
python test/perf/stats_consistency.py --base-url http://127.0.0.1:8080 --db library_db_perf --external-check --reconcile-wait 120
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `--base-url` | `http://127.0.0.1:8080` | 后端地址 |
| `--db` | `library_db_perf` | 专用库名；必须以 `_perf` 或 `_test` 结尾，禁止 `library_db` |
| `--external-check` | 关 | 额外执行直接 SQL 变更并轮询收敛（见下） |
| `--reconcile-wait` | `120` | `--external-check` 每项等待收敛的最长秒数（每 2 秒轮询一次；必须为大于 0 的有限数）。与服务端 `libms.stats.reconcile-ms` / `libms.stats.idle-recheck-ms` 无关，调大服务端周期时要同步调大 |

**默认只读检查项**（均以 DB 实际值为准；今天 = Python 本地日期，与同机 JVM 同日）

- `/stats/overview.onBorrow` == `COUNT(*) WHERE status=1`
- `/stats/overview.todayBorrow` == `COUNT(*) WHERE borrow_date=今天`
- `/stats/overview.todayReturn` == `COUNT(*) WHERE status=2 AND return_date=今天`
- `/stats/trend` 的 `values` 合计 == `COUNT(*) WHERE borrow_month BETWEEN 窗口起点 AND 当前月`（起点 = 今天往前 11 个月的月初，格式 `YYYY-MM`，与后端 12 个月窗口同源）
- `GET /borrow-records?page=1&size=10` 的 `total` == `COUNT(*)`
- `GET /borrow-records?page=1&size=10&status=1|2|3` 的 `total` == `COUNT(*) WHERE status=N`

逐项打印 `[OK]` / `[FAIL]`（附 api 与 db 数值）及 `SUMMARY` 行。默认只读模式仅登录两个账号（`admin`、`librarian01`，后端各写一条 `LOGIN` 审计日志）与 GET 查询，不写业务数据。

**`--external-check` 语义**

在 `try/finally` 中（无论如何都尝试还原）做两类直接 SQL 变更，模拟绕过应用的外部数据变化，然后每 2 秒轮询统计接口直到与数据库新值一致（每项等待上限 `--reconcile-wait` 秒，默认 120）。**必须在无写入流量时运行**：对不改变 `MAX(id)` 的外部 UPDATE/DELETE，进程内计数器只会在空闲全量对账周期重算（默认 `libms.stats.reconcile-ms=30000` + `libms.stats.idle-recheck-ms=60000`，持续写入期间会延后）；外部 INSERT/库重置使 `MAX(id)` 变化则下一轮对账/下一次读即触发重建。直接改库后接口是立即一致还是延迟收敛取决于后端实现，本工具只判定最终是否在等待上限内收敛。

1. 先确保存在 `status=2 AND return_date=今天` 的候选记录：没有时（干净 perf 库/新种子上常见）取最新一条已还记录（`return_date` 非空）临时置为今天构造前置，等 `/stats/overview.todayReturn` 收敛；然后 `UPDATE return_date=昨天`（同时显式写回原 `update_time`，避免 ON UPDATE 改写它）→ 等 `todayReturn` 收敛到 DB 新值 → 还原**最初的** `return_date` 与 `update_time` 并逐项校验（再等接口恢复一致）；没有任何已还记录时 `[SKIP]`（不算 FAIL）。UPDATE 后会回查确认生效。
2. `INSERT` 一条合法 `borrow_record`（`status=1` 在借、`borrow_date=今天`、`due_date=今天+30`、`create_time/update_time=NOW()`）→ 等 `/borrow-records` 的 `total`、`/stats/overview.todayBorrow`、`/stats/trend` 合计同时收敛到 DB 新值 → `DELETE` 该行并校验删除（再等接口恢复一致）；缺少可用 `sys_user` / `book` 行时 `[SKIP]`（不算 FAIL）。

还原失败（UPDATE/DELETE 未生效或校验不符）一律 `[FAIL]`（退出码 1）并打印需人工检查的 SQL 与记录 id。

**退出码**：`0` 全部通过；`1` 存在 `[FAIL]`；`2` 参数/环境错误（`--db` 护栏拒绝、`--base-url` 非法、后端不可达、登录失败、mysql 客户端缺失或数据库不可用等）。`--external-check` 的 `[SKIP]` 不影响退出码。

统计计数的实现与读路径口径见 `docs/22` §5.3/§5.4。

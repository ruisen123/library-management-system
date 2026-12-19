# 参与开发（CONTRIBUTING）

LibMS 是一个个人维护的开源项目：**欢迎 Issue 与 PR，但不承诺响应时间，也不保证每个提议都会被采纳**；是否处理、何时处理由维护者视情况决定（见 [README.md](README.md) 的维护声明）。提交前请先读一遍本文。

## 0. 先聊清楚再动手

- **小改动**（文档修正、错别字、小的 bug 修复）：直接提 PR。
- **新功能 / 新模块 / 改业务规则 / 改表结构 / 改认证**：请先开一个 Issue 说明“要解决什么问题、打算怎么改、影响哪些现有行为”，确认方向后再写代码，避免白做。
- 安全漏洞**不要**开公开 Issue，按 [SECURITY.md](SECURITY.md) 私下报告。

## 1. 开发环境

| 组件 | 版本 |
|---|---|
| JDK | 21 |
| Maven | 3.8+（推荐 3.9） |
| Node.js | **22.13+**（由依赖约束决定，说明见 [docs/18](docs/18_开发与测试导览.md)） |
| MySQL | 8.0 |
| Python | 3.10+（跑黑盒回归；需 `mysql` 客户端） |
| 浏览器测试 | Playwright（`test/browser/node_modules`；仅 `--browser` 或单跑 `test/browser/*.js` 需要，首次在 `test/browser` 下 `npm install` 与 `npx playwright install chromium`） |

快速启动（Docker 或本地）见 [README.md](README.md) 与 [docs/从零开始运行手册.md](docs/从零开始运行手册.md)。

## 2. 最短反馈环与测试

| 改动 | 至少跑 |
|---|---|
| 文档 | `python test/ci_structure_check.py`，确认代码侧 **15/60/17/10** 与 `waitForTimeout 0` 仍 PASS（它只读代码与 SQL，不核对文档里的数字与链接）；核对改动中的相对链接可达，并确认被改章节的旧编号/标题是否仍被其他文档或注释引用；不需要跑全量回归 |
| 前端样式/文案 | `npm run lint:check`、`npm run test:unit`、`npm run build`（`frontend/` 下，先 `npm ci`） |
| 前端页面结构/交互 | 以上 + 受影响的浏览器套件（`test/browser/`，如 `node test/browser/ui_consistency.js` 37 项；见 [docs/18](docs/18_开发与测试导览.md)） |
| 后端逻辑/接口 | `mvn -B test`（`backend/`，170 项：50 纯逻辑 + 120 集成，集成测试用独立库 `library_db_junit`）+ 对应的 Python 套件 + **全量回归**；只改纯逻辑可跑 `mvn -B test -Dtest='!*IntegrationTest'`（不需要 MySQL） |
| 改动 `borrow_record` 状态或 `book.stock` / `totalStock` 的写路径 | 同步 `BorrowStatsTracker` 钩子（`trackBorrow` / `trackReturn` / `trackCompensate`）与 `heldByBook` 计数，补 JUnit 集成测试，并跑 `test/perf/stats_consistency.py`（见 [docs/16 §2.6](docs/16_架构与代码导览.md)、[docs/18](docs/18_开发与测试导览.md) 的“统计一致性检查”） |
| 业务规则数值（借期/续借/额度/罚金/预约天数） | 按 [docs/17_定制指南.md](docs/17_定制指南.md) 同步所有入口与断言（测试里写死了默认值，改完会有断言失败，按失败项同步，不要改回去凑绿）+ `mvn -B test` + 全量回归 |
| 后端统计/计数、查询 SQL、索引/表结构、连接池/事务/配置/依赖 | 按 [docs/22 §5.5](docs/22_性能口径与压测指南.md) 的改动类型表复跑对应性能项（`run_perf.py --profile light` / `medium`、相关写模式 `--writes` / `--writes-fines`（两者互斥，分别跑）或 30 分钟 soak）；统计/计数/查询 SQL 改动另跑 `test/perf/stats_consistency.py`（无写入流量时加 `--external-check`）；并在 PR 里写明环境档、数据档与结果 |
| 前端构建/首屏资源 | 生产构建后跑 `node test/perf/firstscreen.js --url http://127.0.0.1:4173/ --runs 5`（冷/热缓存 LCP 分开报；用法见 [docs/22 §5.5](docs/22_性能口径与压测指南.md)） |
| 新模块 | 按 [docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md) + 同步 `test/ci_structure_check.py` 期望 + 全量回归 |

全量回归（20 套件 612 项 + 专项 4/4 65 项；邮件通道 14 项单列，另跑 `python test/mail/run_mail_test.py`）：

- **命令**：`LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser`。
- **前置**：后端须以 `DB_NAME=library_db_test` 从项目根启动，前端 5173 在跑。
- **说明**：各层测试分别防什么、环境问题与真回归怎么区分，见 [docs/18_开发与测试导览.md](docs/18_开发与测试导览.md)；CI 的“构建与结构断言” job 也会跑结构检查，但它没有文档措辞或断链检查。

## 3. 编码约定（务必遵守）

1. **写操作必须记审计日志**：同一事务内调用 `operationLogService.record(...)`（登录/登出、巡检、通知已读/扫描、预约过期回收等无业务事务可加入的旁路动作走 `recordBestEffort`）。**不要把审计日志改成 `REQUIRES_NEW`**：每个写请求会同时占两条数据库连接，连接池默认 10，并发慢写会互相等待到超时。
2. **权限默认拒绝**：接口没有 `@RequireRole` 会 403；公共接口显式标注（登录、注册由拦截器白名单放行）。前端路由 `meta.roles` 只做界面与导航过滤，真正的访问控制在后端。
3. **空值只用 `null`**：可空+唯一字段用 `StrUtil.isBlank(x) ? null : x`（生成列唯一索引依赖，不能写 `""`）。
4. 新增/修改端点显式重置 `deleted/createTime/updateTime`（逻辑删除/时间由业务代码控制）。
5. 统计 SQL 的“今天”由 Java 传基准日期（别用 MySQL `CURDATE()`）。
6. 规则的魔法数尽量收敛到常量/配置（5 项业务规则走 `application.yml` 的 `libms.rules.*`，巡检 R8 文案/SQL 同源；其余常量见 `FineConstant`、`ReservationConstant`，详见 [docs/17_定制指南.md](docs/17_定制指南.md)）。
7. 不允许把 `.env`、`JWT_SECRET`、真实个人数据写进代码/测试/文档；示例用占位符。
8. **不改历史记录**：日期化的变更记录、既有版本口径不重写；只更新“当前状态”与新增说明。
9. 不要提交 `node_modules/`、`target/`、`dist/`、`.env`、`test/artifacts/` 下生成的报告（已在 `.gitignore` 内；只保留 README）。
10. **统计计数联动**：新增或修改会改变 `borrow_record` 状态、`book.stock` / `totalStock` 的写路径，必须同步 `BorrowStatsTracker` 的钩子（`trackBorrow` / `trackReturn` / `trackCompensate`）与 `heldByBook` 计数，并补集成测试、跑 `test/perf/stats_consistency.py` 验证（见 [docs/16 §2.6](docs/16_架构与代码导览.md)、docs/21）。
11. **浏览器测试禁止固定 sleep**：新增或修改 `test/browser/*.js` 不得调用 `page.waitForTimeout(...)`；用 `test/browser/wait_helpers.js` 的 `waitFor` / `frames` / `poll` 做条件等待。`test/ci_structure_check.py` 会静态拦截 `.waitForTimeout(`，期望值为 0。
12. **前端复用公共封装**：标准“列表 + 查询 + 分页 + 弹窗增删改”页面复用 `frontend/src/composables/` 的 `usePagedList` / `useCrudPage` 与 `frontend/src/components/AppPager.vue`（骨架见 [docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md) 第 8 步）；新页面与关键展示的借阅规则读取用 `useRuleConfig`（`GET /rule/config`）；现有 `RuleConfig.vue` / `BookAssistant.vue` 仍直接调用 `getRuleConfig`，部分兜底默认值仍写死（见 [docs/17_定制指南.md](docs/17_定制指南.md)）。
13. **结构与文档同步**：增删接口、页面或表时同步 `test/ci_structure_check.py` 的期望（15 控制器 / 60 接口 / 17 页面 / 10 表）；改了规则/扩展点/章节号，同步 docs/17、docs/21、docs/16、docs/22 等处的引用。

## 4. 分支与提交

- 从 `master` 开分支：`feat/<简述>`、`fix/<简述>`、`docs/<简述>`、`refactor/<简述>`。
- 提交信息建议 `type(scope): 中文简述`（如 `fix(borrow): 修正续借日期计算`、`docs: 补充升级说明`）。
- 一次提交只做一件事；行为等价重构分开提交，便于回滚。

## 5. PR 检查单（请写进 PR 描述）

- [ ] 改动目的与影响面（接口/表/前端/配置/文档）
- [ ] 行为是否变化；若变化，有无迁移说明/文档同步
- [ ] 跑过的测试与结果（如：`mvn -B test` 170/170；`npm run lint:check` 0/0；`npm run test:unit` 56/56；`npm run build` 通过；全量 20/20 612 + 专项 4/4 65、0 SKIP；只改文档则写 `python test/ci_structure_check.py` 结果）
- [ ] **性能与一致性复核**：改了后端统计/计数、查询 SQL、索引/表结构、连接池/事务/配置/依赖时，说明按 [docs/22 §5.5](docs/22_性能口径与压测指南.md) 跑过哪些性能与一致性检查（如 `run_perf.py --profile light/medium`、`test/perf/stats_consistency.py`、相关写模式 `--writes` / `--writes-fines`（两者互斥）或 30 分钟 soak；前端构建/首屏改动跑 `node test/perf/firstscreen.js`）及环境/数据档/结果，或说明为何不需要
- [ ] 文档：改了规则→docs/17；改了扩展点/新模块→docs/21/docs/16；改了结构期望→`test/ci_structure_check.py`；改了章节号→同步引用（如 docs/16 §2.6、docs/22 §5.3/§5.4/§5.5）
- [ ] 没有提交密钥/`.env`/真实个人信息
- [ ] 没有提交 `node_modules/`、`target/`、`dist/`、`test/artifacts/` 下运行时报告等生成物

## 6. 不接受 / 暂缓（请先开 Issue 讨论）

- 直接引入微服务、服务发现、消息队列、K8s 编排（原因见 [docs/23_架构选择与演进路线.md](docs/23_架构选择与演进路线.md)）。
- 大规模重写/格式化全仓库、改历史提交的 PR。
- 会破坏现有单实例边界、对当前规模没有实际收益的“看起来先进”的组件（先讨论收益与维护成本）。
- 未在 [docs/README.md](docs/README.md) 登记的新增根级目录/新文档体系。

## 7. 行为与沟通

- 对所有参与者遵守 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)（贡献者行为准则）。
- 对事不对人；描述问题给复现步骤/环境/日志。
- 维护者不承诺响应时间，被忽略不代表否定，可能只是没有时间（见 README 维护声明）。
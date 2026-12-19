# 参与开发（CONTRIBUTING）

LibMS 是一个个人开源项目（源自个人毕业设计）：**欢迎 Issue 与 PR，但不承诺响应时间，也不保证每个提议都会被采纳**；是否处理、何时处理由维护者视情况决定（见 README 的维护声明）。提交前请先读一遍本文。

## 0. 先聊清楚再动手

- **小改动**（文档修正、错别字、小的 bug 修复）：直接提 PR。
- **新功能 / 新模块 / 改业务规则 / 改表结构 / 改认证**：请先开一个 Issue 说明“要解决什么问题、打算怎么改、影响哪些现有行为”，确认方向后再写代码，避免白做。
- 安全漏洞**不要**开公开 Issue，按 [SECURITY.md](SECURITY.md) 私下报告。

## 1. 开发环境

| 组件 | 版本 |
|---|---|
| JDK | 21 |
| Maven | 3.8+ |
| Node.js | **22.13+**（依赖要求 node ≥22） |
| MySQL | 8.0 |
| Python | 3.10+（跑黑盒回归；需 `mysql` 客户端） |

快速启动（Docker 或本地）见 [README.md](README.md) 与 [docs/从零开始运行手册.md](docs/从零开始运行手册.md)。

## 2. 最短反馈环与测试

| 改动 | 至少跑 |
|---|---|
| 文档 | CI 的文档检查（无代码改动不需要全量回归） |
| 前端样式/文案 | `npm run lint:check`、`npm run test:unit`、`npm run build`（`frontend/` 下，先 `npm ci`） |
| 前端页面结构/交互 | 以上 + 受影响的浏览器套件（`test/browser/`，见 docs/18） |
| 后端逻辑/接口 | `mvn -B test`（`backend/`）+ 对应的 Python 套件 + **全量回归** |
| 业务规则数值（借期/额度/罚金/预约天数） | 按 [docs/17_定制指南.md](docs/17_定制指南.md) 同步所有入口与断言 + `mvn -B test` + 全量回归 |
| 新模块 | 按 [docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md) + `test/ci_structure_check.py` 期望同步 + 全量回归 |

全量回归（20 套件 612 项 + 专项 4/4 65 项）的前置与命令见 [docs/18_开发与测试导览.md](docs/18_开发与测试导览.md)：
`LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser`（后端须连 `library_db_test`、前端 5173）。

## 3. 编码约定（务必遵守）

1. **写操作必须记审计日志**：同一事务内调用 `operationLogService.record(...)`（登录/巡检为 best-effort 例外）。
2. **权限默认拒绝**：接口没有 `@RequireRole` 会 403；公共接口显式标注。
3. **空值只用 `null`**：可空+唯一字段用 `StrUtil.isBlank(x) ? null : x`（生成列唯一索引依赖，不能写 `""`）。
4. 新增/修改端点显式重置 `deleted/createTime/updateTime`（逻辑删除/时间由业务代码控制）。
5. 统计 SQL 的“今天”由 Java 传基准日期（别用 MySQL `CURDATE()`）。
6. 规则的魔法数尽量收敛到常量/配置（5 项业务规则走 `application.yml` 的 `libms.rules.*`，巡检 R8 文案/SQL 同源；其余常量见 `FineConstant`、`ReservationConstant`，详见 docs/17）。
7. 不允许把 `.env`、`JWT_SECRET`、真实个人数据写进代码/测试/文档；示例用占位符。
8. **不改历史记录**：日期化的变更记录、既有版本口径不重写；只更新“当前状态”与新增说明。
9. 不要提交 `node_modules/`、`target/`、`dist/`、`.env`、`test/artifacts/` 下生成的报告（已在 `.gitignore` 内；只保留 README）。

## 4. 分支与提交

- 从 `master` 开分支：`feat/<简述>`、`fix/<简述>`、`docs/<简述>`、`refactor/<简述>`。
- 提交信息建议 `type(scope): 中文简述`（如 `fix(borrow): 修正续借日期计算`、`docs: 补充升级说明`）。
- 一次提交只做一件事；行为等价重构分开提交，便于回滚。

## 5. PR 检查单（请写进 PR 描述）

- [ ] 改动目的与影响面（接口/表/前端/配置/文档）
- [ ] 行为是否变化；若变化，有无迁移说明/文档同步
- [ ] 跑过的测试与结果（如：`mvn -B test` 170/170；`npm run lint:check` 0/0；`npm run test:unit` 38/38；`npm run build` 通过；全量 20/20 612 + 专项 4/4 65、0 SKIP）
- [ ] **性能复核**：改了后端统计/计数、索引/表结构、连接池/事务/配置/依赖时，说明按 [docs/22 §5.5](docs/22_性能口径与压测指南.md) 跑过哪些性能测试（如 `run_perf.py --profile light/medium`、相关写模式或 30 分钟 soak）及环境/数据档/结果，或说明为何不需要
- [ ] 文档：改了规则→docs/17；改了扩展点/新模块→docs/21/docs/16；改了结构期望→`test/ci_structure_check.py`
- [ ] 没有提交密钥/`.env`/真实个人信息
- [ ] 提交了 `test/artifacts/` 下生成文件之外的多余产物？请删掉（运行时生成物不入库）

## 6. 不接受 / 暂缓（请先开 Issue 讨论）

- 直接引入微服务、服务发现、消息队列、K8s 编排（原因见 [docs/23_架构选择与演进路线.md](docs/23_架构选择与演进路线.md)）。
- 大规模重写/格式化全仓库、改历史提交的 PR。
- 会破坏现有单实例边界、与论文口径无关的“看起来先进”的组件（先讨论收益与维护成本）。
- 未在 `docs/README.md` 登记的新增根级目录/新文档体系。

## 7. 行为与沟通

- 对所有参与者遵守 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)（贡献者行为准则）。
- 对事不对人；描述问题给复现步骤/环境/日志。
- 维护者不承诺响应时间，被忽略不代表否定，可能只是没有时间（见 README 维护声明）。

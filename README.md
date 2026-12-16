# LibMS 图书借阅管理系统

> Spring Boot 3 + Vue 3 的 B/S 图书借阅管理系统，面向中小型图书馆，设 **系统管理员 / 图书管理员 / 读者** 三类角色。

[![CI](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml/badge.svg)](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml)

覆盖图书档案、读者账号、借还办理、预约排队、逾期罚金、数据统计与运行时数据一致性巡检，形成从档案管理到借还闭环的完整链路。

![操作演示](docs/09_demo/demo-2026-12-08b.gif)

> 完整演示（含登录与读者端，52 秒）：[docs/09_demo/demo-2026-12-08b.webm](docs/09_demo/demo-2026-12-08b.webm)
>
> 上图为 2026-12-08 第二版（UI 一致性整改后重录 · 16 秒高光 · 800×450）。此前各版（2026-12-08 凌晨版、2026-11-19 版、2026-10-28 版）已于 2026-12-16 移出仓库（归档到交付备份，git 历史可查），版本对照见 `docs/09_demo/说明.md`。

## 和其他图书管理系统比，多了什么

| 能力 | 做了什么 | 去哪儿核对 |
|---|---|---|
| **运行时数据一致性巡检** | 10 条规则 / 14 项检查，在同一个只读事务内比对库存、在借数、预约与业务记录，输出实际值、期望值与定位，只检测不自动改数据 | 上面演示的第二屏；`backend/src/main/java/com/library/audit/` |
| **自动化回归 612 项** | 20 个套件覆盖接口、边界、安全、并发、巡检、E2E、浏览器端与 UI 一致性，每轮落盘报告 | `test/`；报告落在 `test/artifacts/`（`audit_*.md` 每轮一份、`mail_*.md` 为邮件通道集成测试） |
| **生成列唯一索引** | 用 STORED 生成列解决「逻辑删除后唯一约束仍然撞车」的问题，4 张表落地 | `docs/04_数据库设计.sql`（搜 `uk_isbn`） |
| **密码指纹令牌失效** | 令牌里带密码摘要，改密后旧令牌立即失效，无需服务端会话表 | `AuthServiceImpl`、`JwtUtils`、`AuthInterceptor` |

## 功能特性

| 模块 | 主要内容 |
|---|---|
| 图书档案 | 分类 / 出版社 / 图书维护，封面上传，Excel 批量导入（模板下载 + 逐行错误明细），热门借阅排行 |
| 读者与账号 | 三角色权限，自助注册（按 IP 与全站双窗口限流），借阅额度（可借数 / 欠费阈值 / 证件有效期），冻结与重置密码 |
| 借还办理 | 借书、还书、续借；并发场景防超借（条件更新同时约束库存与读者额度），逾期罚金与赔偿 |
| 预约排队 | 无可借副本时排队，到书通知，待取 7 天由定时任务回收，库存变动自动顺延队列 |
| 站内通知与邮件 | 到书 / 到期 / 逾期 / 欠费 / 证件将到期提醒；通知表兼作邮件 outbox（认领式发送 + 指数退避重试） |
| 数据统计 | 借阅趋势、分类分布、热门排行，多 sheet Excel 报表导出 |
| 权限与审计 | 令牌拦截 + 角色注解（未标注默认拒绝），写操作日志与业务同事务 |

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 21 · Spring Boot 3.2.5 · MyBatis-Plus 3.5.5 · JWT(jjwt 0.12.5) · EasyExcel · Maven |
| 前端 | Vue 3.5 · Element Plus · Pinia · Vue Router 4 · ECharts · Vite 6 |
| 数据库 | MySQL 8.0（10 张表 / 19 个 CHECK 约束） |
| 部署 | Docker Compose（MySQL + 后端 + Nginx 前端，一条命令拉起） |

规模：15 个控制器 / 60 个接口 / 17 个前端页面。

## 快速开始

### 方式一：Docker 一键部署（最快）

```bash
cd deploy/docker
cp .env.example .env      # 填入 MYSQL_ROOT_PASSWORD / MYSQL_PASSWORD / JWT_SECRET
docker compose up -d --build
```

浏览器访问 http://localhost:8088 ，用演示账号 `admin / 123456` 登录。

> `JWT_SECRET` 至少 32 字节，留空时 compose 会直接报错退出（避免用公开占位值启动）。
> 端口由 `WEB_PORT` 控制；Windows 上若 8088 落在系统保留端口段导致绑不上，改成 9088 等未占用端口即可。

### 方式二：本地运行

前置：JDK 21、Maven、Node.js 20.19+（或 22.13+）、MySQL 8.0。

**1) 导入数据库**（建库 + 10 张表 + 演示数据，脚本可重复执行）

```bash
mysql -u root -p --default-character-set=utf8mb4 < docs/04_数据库设计.sql
```

`--default-character-set=utf8mb4` 不能省，否则导入中文会报 `ERROR 1406: Data too long`。

**2) 启动后端**（端口 8080）

```bash
cd backend
mvn clean package -DskipTests
# Windows 用 set，macOS / Linux 用 export
set DB_USERNAME=root
set DB_PASSWORD=你的MySQL密码
set JWT_SECRET=一串至少32字节的随机字符
java -jar target/libms-backend-1.0.0.jar
```

**3) 启动前端**（端口 5173）

```bash
cd frontend
npm install
npm run dev
```

浏览器访问 http://localhost:5173 。

> 数据库口令与 JWT 密钥**只能**通过环境变量注入：`application.yml` 不提供默认值，缺失时后端启动即失败。这是刻意的 fail-fast，用来避免生产环境误用默认口令。

### 方式三：Windows 一键启动

双击根目录的 `一键启动.bat`。脚本会自动读取同目录的 `.env.local`（首次运行时自动生成，内含数据库口令与**随机生成的** `JWT_SECRET`；该文件已被 `.gitignore` 排除，不进仓库），然后依次拉起后端与前端。

## 容器镜像

推送 `backend/` 或 `frontend/` 改动时，Actions 会自动构建并推送到 GitHub Container Registry（已公开，无需登录即可拉取）：

- `ghcr.io/ruisen123/library-management-system-backend:latest`
- `ghcr.io/ruisen123/library-management-system-frontend:latest`

```bash
docker pull ghcr.io/ruisen123/library-management-system-backend:latest
docker pull ghcr.io/ruisen123/library-management-system-frontend:latest
```

> 镜像按 `linux/amd64` 构建；ARM 设备（Apple Silicon、ARM 服务器）拉取时加 `--platform linux/amd64`。
>
> 这两个镜像**不能单独运行**——后端需要 MySQL，前端需要后端。要跑起完整系统仍用 `deploy/docker/docker-compose.yml`（MySQL + 后端 + Nginx 前端三个容器）；单拉镜像只适合排障或二次开发。

## 目录结构

```
backend/    Spring Boot 后端（Java 21，Maven，controller/service/mapper/audit）
frontend/   Vue 3 前端（Vite，views 下 17 个页面）
docs/       数据库脚本、设计与联调文档、从零运行手册、界面截图、演示素材（09_demo/）
test/       自动化回归（Python 黑盒套件 + Playwright 浏览器套件）与 CI 结构断言
deploy/     部署脚本、SQL 迁移与 Docker Compose
.github/    CI 工作流
```

## 测试

分四层，职责不重叠：

| 层 | 覆盖内容 | 入口 |
|---|---|---|
| **Java 单元测试** | 34 项纯逻辑：LIKE 通配符转义、JWT 生成/篡改/过期/启动自检、巡检规则契约、统一响应封装、注册限流窗口、全局异常处理分码（业务失败 500 / 系统异常 503）；不起 Spring 容器、不连数据库 | `cd backend && mvn test -Dtest='!*IntegrationTest'` |
| **Java 集成测试** | 39 项核心不变量：借书扣库存/额度/防重复借阅、并发抢最后一册仅一笔成功、还书回补与图书或读者已删时的整笔回滚、逾期罚金、续借四种拒绝、预约排队与顺延（24 项）；注册防提权/重复校验、登录防爆破与锁定、**密码指纹改密后旧令牌立即失效**、拦截器 401/403、**服务端登出令牌吊销**、**multipart 登录前 401 / 超限前 413 守卫**（15 项）；真实 MySQL 测试库 `library_db_junit` + Spring 上下文，不触碰 `library_db` | `cd backend && mvn test`（需本机 MySQL） |
| **前端单元测试** | 19 项（Vitest，3 个文件）：枚举字典映射与兜底、Blob 下载文件名解析/错误拦截/ObjectURL 释放、用户会话 store（localStorage 恢复与损坏兜底、登录/注册/登出时服务端吊销与本地清态、未缴罚金与待取预约计数） | `cd frontend && npm run test:unit` |
| **自动化回归** | 20 个套件 / 612 项断言：接口、边界、安全、并发、巡检、E2E、浏览器端与 UI 一致性 | `LIBMS_TEST_DB=library_db_test python test/run_all.py --browser`（后端须 `DB_NAME=library_db_test` 启动） |

> 分开的理由：Java 测试在几十秒内保护核心不变量与安全机理（`mvn test` 同时跑 34 项纯逻辑 + 39 项集成测试；CI 的「构建与结构断言」job 起 MySQL 8.0 service 执行）；前端单测覆盖不依赖浏览器的纯逻辑；Python 黑盒验证「系统在真实请求下的行为」，需要已启动的后端与前端。

```bash
# 回归使用专用测试库 library_db_test：后端以 DB_NAME=library_db_test 启动，绝不触碰演示库 library_db
# PowerShell: $env:DB_NAME="library_db_test"; $env:LIBMS_TEST_DB="library_db_test"；bash: export ...
LIBMS_TEST_DB=library_db_test python test/run_all.py --browser
```

判定标准是退出码为 0、通过数可解析且与注册的期望数一致；每轮报告写入 `test/artifacts/`。

> **口径说明**：612 是「断言条数」，不是「测试用例数」，也不是代码覆盖率。一个用例可能贡献多条断言，同一场景的多个断言也不等于多个独立场景。本项目没有接 JaCoCo 之类的覆盖率工具——主测试是 Python 黑盒 + Playwright，产生不了 Java 覆盖率，硬接会得到一个与真实覆盖无关的数字。判断测试强度请看各套件的覆盖范围（接口 / 边界 / 安全 / 并发 / 巡检 / E2E / 浏览器 / UI 一致性），而不是只看总数。

> **隔离护栏（2026-12-16）**：回归只重置专用测试库 `LIBMS_TEST_DB`（推荐 `library_db_test`），默认拒绝指向 `library_db`（确需重置演示库要再设 `LIBMS_TEST_DB_ALLOW_MAIN=1`）；未设置时预检与 `reset_seed()` 直接拒绝执行；预检还会用临时探测账号登录，确认 8080 后端确实连着同一个测试库。

**CI 覆盖范围**（`.github/workflows/ci.yml`，每次 push 触发）：

- `构建与结构断言`：起 MySQL 8.0 service 跑 `mvn -B package`（34 项单元测试 + 39 项集成测试，集成测试自建 `library_db_junit`）、`npm ci`（不再有 `|| npm install` 兜底）、`npm run lint:check`（eslint **0 error 0 warning** 门禁）、`npm run test:unit`（Vitest 19 项）、前端构建，以及 `test/ci_structure_check.py`——把本文档里的 15 / 60 / 17 / 10 四个数字与代码绑定，任一处对不上就失败
- `全量回归（含 UI 一致性）`：ubuntu runner 上起 MySQL 8.0 service（`MYSQL_DATABASE=library_db_test`、`LIBMS_TEST_DB=library_db_test`、后端 `DB_NAME=library_db_test`）、构建并启动后端 jar、起 vite dev server、安装 Playwright，跑 `test/run_all.py --browser`

CI 实测结果：**20/20 套件、612 项断言、0 失败**（专项 4 套件 65 项另计，含 2026-12-10 新增的 `gap_guard_test` 12 项断言盲区守卫）。本机历史报告见 `test/artifacts/`。

## 实测性能

数据来自 `test/perf/bench_api.py`，原始报告见 `test/artifacts/bench_api_20261024_2310.md`（2026-10-24 实测）。

**响应时间**（预热 5 次 + 采样 20 次取均值）

| 场景 | 数据量 | 耗时 | 指标 |
|---|---|---|---|
| 用户登录 | 常规 | 74.0 ms | ≤ 500 ms |
| 用户列表分页 | 常规 | 25.6 ms | ≤ 500 ms |
| 月度借阅趋势聚合 | 万级 | 34.1 ms | ≤ 500 ms |
| 借阅热度排行 TOP10 | 万级 | 19.8 ms | ≤ 500 ms |
| 在借记录查询（返回 5 万条） | 万级 | 26.1 ms | ≤ 500 ms |
| 图书关键词中缀检索（返回 1 万条） | 万级 | 27.4 ms | ≤ 500 ms |

**并发容量**（每接口 300 次请求，错误数均为 0）

| 并发 | 接口 | QPS | P95 | P99 |
|---|---|---|---|---|
| 50 | 统计总览查询 | 1574.7 | 32.9 ms | 39.1 ms |
| 50 | 借阅记录查询 | 1436.1 | 37.5 ms | 47.5 ms |
| 50 | 图书列表查询 | 1328.6 | 43.1 ms | 50.4 ms |
| 10 | 用户登录 | 134.8 | 89.3 ms | 91.6 ms |

**一致性巡检开销**（10 条规则 / 14 项检查，万级数据）

| 规则 | 耗时 |
|---|---|
| R1 库存自洽（JOIN 改写） | 98 ms |
| R10a–R10d 已删数据族 | 57–59 ms |
| **14 项串行合计** | **约 925 ms** |

> 「万级」= 1 万图书 + 5 万借阅记录。原始报告未记录测试机硬件配置，横向对比时请留意这一点。

## 开发过程

`test/artifacts/` 现存 **96 份** `audit_*.md` 与 **8 份** `mail_*.md`（合计 104 份，报告本体共 **0.43 MB**；该目录 24.8 MB 里其余体积是截图、xlsx 等测试产物，不是报告）。

之所以有这么多份：每次改动后都跑一遍全量回归并把报告落盘，而不是攒到最后一次性验证。这些报告也可反向核对——某轮修了哪个缺陷、当时断言数是多少，都能在对应的报告里查到。

> 目录说明里写的保留策略是「只留最近 10 份 `audit_*.md`」，2026-11-02 执行过一次（112 → 10）；此后每轮新报告只新增、没有再按策略清理，所以累积到现在 96 份。真要瘦身时按该目录 `README.md` 的命令执行，**动手前先看那里的「被引用、不能删」清单**——设计文档、门禁脚本与 `docs/13` 各引用了其中几份当证据。


## 文档

- `docs/从零开始运行手册.md` —— 从安装 MySQL 到浏览器登录的完整步骤（0 基础可照抄）
- `docs/04_数据库设计.sql` —— 建库建表脚本 + 种子数据，含 CHECK 约束与生成列唯一索引
- `docs/07_前后端联调说明.md` —— 接口约定与联调说明
- `deploy/docker/README.md` —— 容器部署、端口排查与数据卷说明
- `docs/14_运维与故障处置手册.md` —— **装好之后怎么维护**：备份/恢复实测步骤、误删数据找回（含唯一索引冲突的正确处理）、换机迁移、故障对照表、**管理员忘记密码时怎么恢复**、断电与异常关闭后怎么处理
- `docs/15_交付验收报告.md` —— **这套系统能不能交出去**：按「管理员会遇到的 8 件事」逐条给结论与实测证据，附已知不足清单与自验步骤

## 说明

- 演示账号 `admin / 123456` 来自种子数据，正式使用前请修改。
- 接口文档（Knife4j）默认关闭，需要时显式设置 `APP_API_DOCS_ENABLED=true`。
- 邮件通道默认关闭（`MAIL_ENABLED=false`），关闭时站内通知照常工作。

## 依赖安全说明

仓库启用了 Dependabot。2026-10-31 对 14 条告警逐条核定并处置（全部 dismiss）：

- **vite / esbuild / postcss-selector-parser / brace-expansion**（11 条）：开发期构建工具（devDependencies）及其传递依赖，不进入 `vite build` 产物。
- **follow-redirects**（2 条）：axios 的 Node 适配器传递依赖；浏览器构建使用 fetch/XHR 适配器，实测 `frontend/dist` 中该包代码 **0 处**（`maxRedirects` 仅为 axios 通用配置项名）。
- **echarts 5.6.0**（1 条，medium）：唯一进入产物的依赖；图表配置全部硬编码于前端，不接受外部输入，计划后续升级 6.x。

生产运行形态为 Docker Compose + Nginx 静态托管，**不启动 vite dev server**，上述开发期依赖的漏洞在交付形态下不可达。

**截至 2026-11-04 本机实测**（`npm audit --json`）：全量 **20 条（3 high / 17 moderate，0 critical）**，`npm audit --omit=dev` 生产依赖 **2 条（1 high / 1 moderate：echarts、follow-redirects）**。新增条目集中在 eslint 链的开发期依赖（`eslint`、`glob`、`minimatch`、`flat-cache` 等），同样不进 `vite build` 产物。

上列 **14 条**为 2026-10-31 GitHub Dependabot 的告警口径，与本机 npm 告警库不同步（前者按 GitHub Advisory 库、后者按本机 `npm audit` 时的公告快照），两个数字不互相替代。

**2026-12-08 GitHub 侧复验**（`GET /repos/ruisen123/library-management-system/dependabot/alerts?state=open`）：**5 条 open —— 1 critical / 3 high / 1 medium**，逐条落在上文已论证的两类里，**无一进入构建产物**：

| 包 | 严重度 | 引入链 | 实际暴露面 |
|---|---|---|---|
| cross-spawn ×3 | critical + high ×2 | eslint（devDependencies，`dev: true`） | 只在开发机跑 lint 时存在；`frontend/dist` 中 `cross-spawn`/`child_process` 命中 **0** |
| glob ×1 | medium | rimraf（devDependencies，`dev: true`） | 同上，产物命中 **0** |
| follow-redirects ×1（1.16.0） | high | axios 的 Node http adapter | 浏览器走 XHR/fetch 适配器；产物中 `follow-redirects` 命中 **0**，仅 `maxRedirects` 作为 axios 通用配置项名出现 1 处；本项目 `test/` 无 `require('axios')`，无 Node 端调用 |

复验命令（可重跑）：`grep -r "follow-redirects\|cross-spawn\|child_process" frontend/dist` → 0 命中；`node -e "const p=require('./package-lock.json').packages; console.log(p['node_modules/cross-spawn'].dev, p['node_modules/glob'].dev)"` → `true true`。

**处置结论：本轮不升级。** 理由与代价：升级 cross-spawn/glob 要连带把 eslint、rimraf 抬大版本（回归风险与本次交付无关）；follow-redirects 的漏洞只在 Node 端 axios 适配器路径生效，而本项目前端是浏览器应用、测试脚本不用 axios。唯一进入产物的仍是 `echarts 5.6.0`（图表配置硬编码、不接受外部输入），计划与 vite 一并升级到 6.x。

**2026-12-10 起暂停自动 PR**：为让交付前的仓库保持干净，`.github/dependabot.yml` 四个 ecosystem（npm backend / npm frontend / maven / github-actions）的 `open-pull-requests-limit` 已置 **0**——不再自动开依赖升级 PR。此前累积的 5 个 PR（#19 axios / #20 element-plus / #21 vue / #24 mybatis-plus / #25 playwright）已关闭、对应分支已删除，仓库当前 **open PR = 0**、远程分支仅 `master`。**安全告警不受影响**（仍走 security updates 通道），升级方案同上；需要恢复自动升级时把 `open-pull-requests-limit` 改回 1~3 即可。核查命令：`git ls-remote --heads origin` 与 `GET /repos/ruisen123/library-management-system/pulls?state=open`。

**2026-12-16 依赖治理 C 方案（当前状态）**：前端依赖已完成最小修复升级——`vitest` 2.1.9→4.1.12、`vite` 5.4.21→6.4.6、`echarts` 5.6.0→6.1.0、`eslint` 8.57.1→10.17.0（配 `eslint-plugin-vue` 10.13.0 / `@vue/eslint-config-prettier` 10.2.0 / `@eslint/js` 10.0.1 / `globals` 17.15.0 / `vue-eslint-parser` 10.5.1，ESLint 配置由 `.eslintrc.cjs` 迁移为 flat config `eslint.config.js`），`npm audit fix` 升级 `follow-redirects` 1.16.3、`cross-spawn` 7.1.2、`brace-expansion` 5.1.5、`postcss-selector-parser` 7.2.1、`semver` 7.8.6。本机实测：`npm audit` 与 `npm audit --omit=dev` 均 **0 条**；`npm ci` 可复现；`npm run lint:check` 0 error 0 warning；`npm run test:unit` 3 文件 19/19；`npm run build` 通过；全量回归 20/20 套件 612 项 + 专项 4/4 65 项（报告 `test/artifacts/audit_20261216_213200.md`）；后端 `mvn -B test` 73/73。GitHub Dependabot 复核与完整记录见 `内部资料/2026-12-16_依赖治理C方案/README.md`。

## 许可

MIT，见 [LICENSE](LICENSE)。

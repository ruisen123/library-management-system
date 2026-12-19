# LibMS 图书借阅管理系统

[![CI](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml/badge.svg)](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

面向 **中小型图书馆 / 院系资料室 / 单位书屋** 的 B/S 图书借阅管理系统：Spring Boot 3 + Vue 3 + MySQL 8，**一条 `docker compose up` 即可运行**，也可以按文档自行改规则、加页面、加模块。

> 演示素材（录屏/截图）不在仓库中分发；部署后使用 `admin / 123456` 登录即可直接体验。

## 适合谁 / 不适合谁

| 适合 | 不适合（当前版本的设计边界） |
|---|---|
| 单馆、单实例部署；管理员 + 图书管理员 + 读者三类角色 | 多馆/多租户、需要按馆隔离数据的 SaaS |
| 期望简单部署、愿意按文档自己微调的单位或个人 | 需要开箱即用的商业级运维支持与长期维护承诺 |
| 藏书从几百到数万册、日常借还几十到上百笔/天 | 需要条码枪、校园统一认证、在线支付、短信/微信通知的完整商业系统（这些**没有实现**，需要自行扩展） |
| 愿意用 1–4 个 CPU 核、2–8 GB 内存的小型服务器/小主机 | 强依赖高可用、多实例负载均衡的场景（当前是单实例；限流与令牌黑名单在进程内存） |

界面语言：简体中文。代码与文档均可自行 fork 修改（MIT）。

## 功能特性

| 模块 | 能力 |
|---|---|
| 图书档案 | 分类 / 出版社 / 图书维护、封面上传、Excel 批量导入（模板下载 + 逐行错误明细）、热门借阅排行 |
| 读者与账号 | 三角色权限（系统管理员 / 图书管理员 / 读者）、自助注册（按 IP 与全站双窗口限流）、借阅额度（可借数 / 欠费阈值 / 证件有效期）、冻结与重置密码 |
| 借还办理 | 借书、还书、续借；并发防超借（数据库条件更新同时约束库存与读者额度）、逾期罚金与赔偿 |
| 预约排队 | 预约取书保留期、到期自动回收 + 管理员手动触发；借书/续借与预约资格联动 |
| 检索与报表 | 图书检索、借阅统计、热门排行、Excel 报表导出（4 个 sheet） |
| 站内通知 / 邮件 | 消息中心 + 顶栏铃铛；邮件通道默认关闭（outbox 表驱动，配好 SMTP 后可开启） |
| 数据一致性巡检 | 10 条规则 / 14 项检查，只读事务内核对库存、在借数、预约、罚金等；只检测定位不自动改数据（管理员在数据总览页执行） |
| 安全 | JWT 令牌（`token` 请求头）、BCrypt、密码指纹使改密后旧令牌失效、登录防爆破、服务端登出（单实例内存黑名单）、`@RequireRole` 默认拒绝 |

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 21 · Spring Boot 3.5.16 · MyBatis-Plus 3.5.5 · JWT (jjwt 0.12.5) · EasyExcel 4.0.3 · Maven |
| 前端 | Vue 3.5 · Element Plus · Pinia · Vue Router 4 · ECharts 6.1 · Vite 6 |
| 数据库 | MySQL 8.0（10 张表 / 19 个 CHECK 约束） |
| 部署 | Docker Compose（MySQL + 后端 + Nginx 前端），默认只暴露前端端口 |
| 测试 | JUnit 5 · Vitest · Python 黑盒回归 · Playwright 浏览器测试 |

## 快速开始（Docker，推荐）

```bash
cd deploy/docker
cp .env.example .env
# 编辑 .env：至少填 MYSQL_ROOT_PASSWORD、MYSQL_PASSWORD、JWT_SECRET（≥32 字节随机串）
docker compose up -d --build
```

- 浏览器打开 <http://localhost:8088>，演示账号 **admin / 123456**。
- 首次构建会拉取/构建镜像（Maven 构建后端、npm 构建前端），视网络约 3–10 分钟；MySQL 首次初始化约 1–2 分钟，三容器均 `healthy` 后即可登录（`docker compose ps`）。
- 端口由 `WEB_PORT` 控制（默认 8088）；Windows 上若落在系统保留端口段，改成 9088 等即可。
- 重置演示数据：`docker compose down -v`（会清空 MySQL 卷与上传卷）。

> ⚠️ **演示账号 `admin / 123456` 仅用于本地体验**。任何可被他人访问的部署，请先：
> 1. 在 `.env` 里换成强口令与随机 `JWT_SECRET`（`.env` 不入库、不外发）；
> 2. 登录后立即修改 `admin` 密码，并停用/删除不需要的演示读者账号（步骤见 `docs/14_运维与故障处置手册.md` 与 `SECURITY.md`）；
> 3. 在前端前面加 HTTPS 反向代理，不要直接暴露 3306/8080。

常见问题（拉镜像慢、端口占用、`JWT_SECRET` 报错、初始化慢、如何改端口等）见 [docs/从零开始运行手册.md](docs/从零开始运行手册.md) 与 [docs/14_运维与故障处置手册.md](docs/14_运维与故障处置手册.md)。

## 本地开发运行

前置：**JDK 21**、**Maven 3.8+**、**Node.js 22.13+**（依赖要求 node ≥22）、**MySQL 8.0**。

```bash
# 1) 导入数据库（建库 + 10 张表 + 演示数据；可重复执行）
mysql -u root -p --default-character-set=utf8mb4 < docs/04_数据库设计.sql

# 2) 启动后端（端口 8080）
cd backend
mvn clean package -DskipTests
# 以下凭据只通过环境变量注入；Windows 用 set，macOS/Linux 用 export
export DB_USERNAME=root
export DB_PASSWORD=你的MySQL密码
export JWT_SECRET=至少32字节的随机字符串
java -jar target/libms-backend-1.0.0.jar

# 3) 启动前端（端口 5173；另开终端）
cd frontend
npm ci
npm run dev
```

浏览器打开 <http://localhost:5173>。Windows 也可双击根目录 `一键启动.bat`（首次会要求 `.env.local` 里的数据库口令并自动生成随机密钥；仅限本机演示）。

## 配置（`.env` / 环境变量）

| 变量 | 说明 | 默认 |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` / `MYSQL_PASSWORD` / `MYSQL_USER` | 容器内 MySQL 的 root / 应用账号（Docker 部署必填前两个） | — |
| `MYSQL_DATABASE` | 库名，**保持 `library_db`**（`docs/04_数据库设计.sql` 内写死了库名） | `library_db` |
| `WEB_PORT` | 对外访问端口（仅前端发布该端口） | `8088` |
| `JWT_SECRET` | JWT 签名密钥（≥32 字节）；缺失时后端/Compose 直接报错退出，是刻意的 fail-fast | — |
| `JWT_EXPIRE` | 令牌有效期（毫秒） | `86400000`（24 小时） |
| `CORS_ALLOWED_ORIGIN` | 允许的前端来源，逗号分隔；同源反代时可不改 | 按 `WEB_PORT` 生成 |
| `APP_TRUST_FORWARDED_HEADER` | 信任反代写入的 `X-Forwarded-For`（限流/审计 IP 用） | `true`（容器） |
| `APP_API_DOCS_ENABLED` | 是否开放 `/doc.html`、`/v3/api-docs` | `false` |
| `MAIL_ENABLED` / `MAIL_HOST` / `MAIL_PORT` / `MAIL_USERNAME` / `MAIL_PASSWORD` … | 邮件通道（默认关闭，站内通知照常可用） | 关闭 |
| `FILE_UPLOAD_DIR` | 上传目录（封面） | 相对启动目录 `./upload`；容器内 `/app/upload` |

完整列表、邮件/反向代理/TLS 建议见 [docs/14_运维与故障处置手册.md](docs/14_运维与故障处置手册.md) 与 [deploy/部署说明.md](deploy/部署说明.md)。

## 想改点什么？

- **[docs/17_定制指南.md](docs/17_定制指南.md)**：改借期、续借天数、默认可借上限、日罚金、预约保留天数、品牌/文案、种子数据——每项写明 `文件:行号`、改动影响、改完要跑哪些测试。
- **[docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md)**：按一个真实模块走完“后端 6 个文件 + 前端 2 个文件 + 路由 + 测试”的 10 步。
- **[docs/21_扩展点地图.md](docs/21_扩展点地图.md)**：加字段、加通知类型、加巡检规则、加报表、加页面分别要动哪里。
- **[docs/16_架构与代码导览.md](docs/16_架构与代码导览.md)**：模块图、请求链路、认证机制、读代码路线。

## 测试

```bash
# 前端检查与单测（Node 22.13+）
cd frontend
npm run lint:check
npm run test:unit        # Vitest
npm run build

# 后端测试（170 项：纯逻辑 + 集成；集成测试用独立库 library_db_junit，不碰 library_db）
cd backend
mvn -B test

# 全量黑盒回归（20 套件 612 项，含 5 个浏览器套件（其中 UI 一致性 37 项）；需要先起后端与前端，详见 docs/18_开发与测试导览.md）
# 后端以 DB_NAME=library_db_test 启动（绝不触碰演示库 library_db），前端 5173
LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser
```

最短反馈环、单套件运行方式与常见失败解释见 [docs/18_开发与测试导览.md](docs/18_开发与测试导览.md)。

## 性能与容量

- 当前版本是**单实例**：限流（注册 5 次/60 分钟·IP、全站 200 次/60 分钟）、令牌黑名单、预约过期扫描互斥、统计计数都在进程内存里；不支持多实例共享。
- 统计计数（`/stats/overview` 的 onBorrow / todayBorrow / todayReturn、`/stats/trend`、`/borrow-records` 无筛选与仅状态筛选的总数，以及 `PUT /books/{id}` 库存自洽校验的按书“在借+已赔偿”计数）由进程内精确计数器维护（单实例；启动/重启时从数据库全量重建；应用外直接 INSERT 或库重置在最迟下一次读或下一轮对账（约 30 秒内）重建；不改变 `MAX(id)` 的外部 UPDATE/DELETE 只在无写入流量时的空闲全量对账周期收敛（默认约 60 秒，持续写入期间延后））。
- 最低配置、负载模型、指标、实测结果与“怎么在你自己的机器上复跑压测”见 **[docs/22_性能口径与压测指南.md](docs/22_性能口径与压测指南.md)**：2026-12-17 起多轮实测（含 12-18 晚结构性优化复测，详见 §8）——
  - **结构性优化后复测（2026-12-18 晚，现行结论）**：30 分钟写混合 soak（开发机 C，20 并发，M 档，`--writes`）**2,433,998 请求 / 0 错误 / 1352.04 rps / p95 21.96 ms / 漂移 −0.90 ms**；`--writes-fines` **2,984,380 / 0 / 1657.80 rps / p95 18.86 ms / 漂移 −0.39 ms**；限额档 Docker 30 分钟 `--writes`：2C2G **556,147 / 0 / 308.95 rps / p95 101.29 ms / 漂移 −4.52 ms**、2C4G **536,072 / 0 / 297.77 rps / p95 102.34 ms / 漂移 −5.09 ms**、4C8G **1,095,979 / 0 / 608.84 rps / p95 74.15 ms / 漂移 −7.75 ms** → 全部 0 错误且**「延迟不持续上扬」通过**（进程内写穿精确统计计数；实现与口径见 docs/22 §5.3，数据见 §8 末尾）。
  - **只读负载**（Docker 限额模拟 2C2G / 2C4G / 4C8G + 开发机 C 参照，M 档数据）：三档轻载 p95 70.9–107.7 ms、0 错误；4C8G 中载（40 并发）p95 292.8 ms 达标，2C4G 30 并发 494.2 ms 达标、40 并发 503.9 ms 略超 500 ms 线；开发机 C 30 分钟**只读** soak p95 62.0 ms、0 错误。**L 档**（开发机 C 参照：20000 书 / 5000 读者 / 100000 借阅 / 500000 日志）：巡检 3 次 359–389 ms（≤10 s 达标）；只读 light p95 86.9 ms / medium（40 并发）p95 253.3 ms。
  - **写负载**（`run_perf.py --writes`，读:写 80:20）：开发机 C M 档「借书→续借→还书」40 并发 60 s：`POST /borrow` p95 45.6 ms、`POST /renew` p95 43.7 ms、`POST /return` p95 45.3 ms，0 错误（53843 请求，895 req/s）。**限额档写负载**（三档，`--writes` 借还续；M 档）：light/medium 写接口 p95 全部在线内（≤300 / ≤800 ms 草案；6 次 52,577 请求 0 错误），但 2C2G/2C4G 40 并发下 `/stats/overview` p95 614.7 / 604.0 ms 超 500 ms 线（4C8G 全部在线内）。**预约→取消写负载**（开发机 C，L 档）：修复前 9,057 请求中 1 次预约跨书死锁（503），修复（普通读 MAX + 写事务 READ COMMITTED + 5 项并发回归）后 62,583 请求 0 错误、3,766 轮预约→取消全部成功。
  - **罚金/赔偿写负载**（`run_perf.py --writes-fines`，与 `--writes` 互斥，读:写 80:20，写子任务 C「借书→赔偿登记→罚金缴款→补回库存」权重 20）：参数与失败语义见 [docs/22 §5.2](docs/22_性能口径与压测指南.md)；每轮真实写入 1 条 COMPENSATED 借阅、1 条已缴罚金、1 条 FINE_UNPAID 站内通知与若干操作日志，`book.totalStock` 每轮 +1、`book.stock` 回原值（读者在借数净 0，可无限循环），**仅限专用 perf 库**。开发机 C M 档实测（详见 docs/22 §8）：light 15,897 请求 / 0 错误 / p95 32.05 ms；medium 71,135 / 0 / p95 65.10 ms；早期 30 分钟 soak 1,223,903 / 0 / p95 89.06 ms、漂移 +79.36 ms（当时未通过；2026-12-18 晚写穿计数优化后复测 2,984,380 / 0 / p95 18.86 ms / 漂移 −0.39 ms，通过；见上）；限额档未跑。
  - **限额档 30 分钟混合写 soak**（20 并发，含预约→取消，修复后镜像）：三档 0 错误，但 p95 后段比前段上扬 +84.0～+89.4 ms、吞吐下降 19.4～63.1 req/s → **未通过「延迟不持续上扬」线**（根因已定位为数据增长下的 O(N) 统计/计数 SQL；2026-12-18 落地 borrow_record 统计索引优化后，开发机 C 30 分钟复测 1,317,045 请求 / 0 错误 / p95 61.24 ms / 吞吐 731.65 req/s / 漂移 +39.93 ms，仍未通过）。同日限额档重跑：三档 light/medium 全部 0 错误，`/stats/overview` 40 并发 p95 回落 500 ms 线内（2C2G 614.7→451.1、2C4G 604.0→413.0 ms）；2C2G 30 分钟 soak 310,524 请求 / 0 错误 / p95 195.60 ms / 漂移 +6.53 ms（大幅改善但仍为正漂移，未判通过；2C4G/4C8G soak 未重跑）。**2026-12-18 晚写穿计数优化后复测：2C2G / 2C4G / 4C8G 三档 30 分钟 soak 均 0 错误、Δp95 分别为 −4.52 / −5.09 / −7.75 ms（通过）**，见 §8 末尾；与开发机 C 的 30 分钟只读 soak 负载不同）。
  - 生产构建首屏（headless Chromium，5 样本）：冷缓存 LCP 中位 144 ms、热缓存 48 ms。数字只在上述环境 / 数据 / 负载下成立，详见 docs/22 §8。
- 不做微服务/多实例负载均衡；为什么、何时才需要，以及真实会遇到的瓶颈与首选解法见 [docs/23_架构选择与演进路线.md](docs/23_架构选择与演进路线.md)。

## 文档地图

完整索引见 [docs/README.md](docs/README.md)。常用入口：

| 文档 | 内容 |
|---|---|
| [docs/从零开始运行手册.md](docs/从零开始运行手册.md) | 从安装 MySQL 到登录的完整步骤（Docker 与本地） |
| [docs/14_运维与故障处置手册.md](docs/14_运维与故障处置手册.md) | 备份/恢复、误删找回、换机迁移、忘记管理员密码、故障对照 |
| [docs/16_架构与代码导览.md](docs/16_架构与代码导览.md) · [docs/18_开发与测试导览.md](docs/18_开发与测试导览.md) | 代码结构、请求链路、测试矩阵 |
| [docs/17_定制指南.md](docs/17_定制指南.md) · [docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md) · [docs/21_扩展点地图.md](docs/21_扩展点地图.md) | 改规则、加模块、扩展点 |
| [docs/19_升级与迁移.md](docs/19_升级与迁移.md) | 版本升级、`deploy/sql/` 迁移脚本、回滚 |
| [docs/22_性能口径与压测指南.md](docs/22_性能口径与压测指南.md) · [docs/23_架构选择与演进路线.md](docs/23_架构选择与演进路线.md) | 性能口径与演进边界 |
| [CONTRIBUTING.md](CONTRIBUTING.md) · [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) · [SECURITY.md](SECURITY.md) | 参与开发、行为准则与报告安全问题 |
| [docs/02](docs/02_系统定义与功能规划.md)–[docs/07](docs/07_前后端联调说明.md) | 需求/业务流程、数据库设计、设计总览、UI 风格、前后端联调 |

## 目录结构

```
backend/      Spring Boot 3 后端（controller / service / mapper / entity / dto / vo / audit / config…）
frontend/     Vue 3 前端（views / components / api / router / stores / utils）
deploy/       部署文档、Nginx 配置、启停/备份/清理脚本、Docker Compose、SQL 升级补丁
docs/         使用 / 开发 / 定制 / 运维 / 架构 / 性能文档
test/         Python 回归套件、浏览器测试、性能脚本、测试夹具与说明
一键启动.bat  Windows 本地演示用一键启动（需本机 JDK 21 / Node 22.13+ / MySQL 8）
```

## 项目状态与维护声明

- 本项目源自个人毕业设计，现作为开源项目持续打磨；当前版本见 GitHub Releases。
- **这是一个个人维护的项目，不承诺长期维护**：不提供 SLA、不保证响应时间、不保证每个 Issue/PR 都会被处理，也不提供商业支持或公共在线演示。是否处理、何时处理由维护者视情况自行决定。
- **AI 辅助声明**：项目开发过程中使用过 AI 编程助手（辅助编写代码、测试与文档）；所有内容均经作者审阅、实测并对许可合规负责，未复制第三方受版权保护的代码。
- 使用本软件产生的任何后果由部署/使用方自行承担（详见 [LICENSE](LICENSE) 与 [SECURITY.md](SECURITY.md)）。公开或生产使用前请完成上文的安全事项。

## 许可

- **本项目自有代码、脚本、文档与测试**：MIT，见 [LICENSE](LICENSE)。
- **第三方依赖与示例素材**：分别适用其各自许可（含 Apache-2.0、MIT、BSD-3-Clause、EPL、MulanPSL-2.0、GPLv2 + FOSS Exception 等），清单与全文见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `third-party-licenses/`。
- 仓库内的示例封面（`frontend/public/covers/*.jpg`）是用 CC0/公有领域底图自制的演示图（来源见 [frontend/public/covers/ATTRIBUTION.md](frontend/public/covers/ATTRIBUTION.md)），**不是**出版社真实封面；替换自有封面时请确保有权使用。整个仓库/交付包不应被表述为"单一 MIT"。

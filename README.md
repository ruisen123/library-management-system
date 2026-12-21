# LibMS 图书借阅管理系统

[![CI](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml/badge.svg)](https://github.com/ruisen123/library-management-system/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

面向 **中小型图书馆 / 院系资料室 / 单位书屋** 的 B/S 图书借阅管理系统：Spring Boot 3 + Vue 3 + MySQL 8，**配好 `.env` 后，一条 `docker compose up -d --build` 即可运行**，也可以按文档自行改规则、加页面、加模块。

> **三个关键词**：单实例边界清楚 · 规则可配置 · 有可复跑的实测证据
>
> 当前规模：**10 张表 · 15 个控制器 / 60 个接口 · 17 个页面组件**；界面为简体中文；**单实例部署，邮件通道默认关闭**。
>
> 演示素材（录屏/截图）不在仓库中分发；部署后使用 `admin / 123456` 登录即可直接体验（仅限本地体验，见下方警告）。

## 适合谁 / 不适合谁

| 适合 | 不适合（当前版本的设计边界） |
|---|---|
| 单馆、单实例部署；系统管理员 + 图书管理员 + 读者三类角色 | 多馆 / 多租户、需要按馆隔离数据的 SaaS |
| 期望简单部署、愿意按文档自己微调的单位或个人 | 需要开箱即用的商业级运维支持、SLA 或长期维护承诺 |
| 藏书从几百到数万册、日常借还几十到上百笔/天，愿意用 1–4 个 CPU 核、2–8 GB 内存的小型服务器或小主机 | 需要条码枪、统一身份认证（SSO）、在线支付、短信/微信通知的完整商业系统（这些**没有实现**，需要自行扩展） |
| 简体中文、PC 浏览器使用场景 | 强依赖高可用、多实例负载均衡的场景（**当前是单实例**；限流、令牌黑名单、统计计数都在进程内存里） |

**当前版本是单实例；邮件通道默认关闭（站内通知照常可用）；不提供公共在线演示。** 界面语言为简体中文；自有代码与文档可自行 fork 修改（MIT，第三方依赖与示例素材另有许可，见文末「许可」）。

## 技术栈

| 层 | 选型（精确版本以 `backend/pom.xml` 与 `frontend/package-lock.json` 为准） |
|---|---|
| 后端 | Java 21 · Spring Boot 3.5.16（Spring Framework 6.2.19 / Tomcat 10.1.63 / Jackson 2.21.10）· MyBatis-Plus 3.5.5 · JWT（jjwt 0.12.5）· EasyExcel 4.0.3（POI 5.4.0）· Knife4j 5.0.0（默认关闭）· Maven 3.8+ |
| 前端 | Vue 3.5.44 · Element Plus 2.14.7 · Pinia 2.3.1 · Vue Router 4.6.4 · ECharts 6.1.0 · Vite 6.4.6 · Node.js 22.13+ |
| 数据库 | MySQL 8.0（10 张表 / 19 个 `CHECK` 约束 / 22 个 `idx_*` 索引 / 8 个唯一索引，其中 6 个生成列唯一索引） |
| 部署 | Docker Compose：MySQL + 后端 + Nginx 前端；默认只暴露前端端口 8088 |
| 测试 | JUnit 5 · Vitest · Python 黑盒回归 · Playwright 浏览器测试 |

选型理由与代价见 [docs/02 系统定义与范围](docs/02_系统定义与功能规划.md) §四；完整版本线与漏洞复测见 [docs/24 工程质量与验证实录](docs/24_工程质量与验证实录.md) §5。

## 快速开始

### Docker 一键启动（推荐）

前置：Docker Desktop（Windows / macOS）或 Docker Engine + Docker Compose v2（Linux），外加浏览器。

```bash
cd deploy/docker
cp .env.example .env
# 编辑 .env：至少填 MYSQL_ROOT_PASSWORD、MYSQL_PASSWORD、JWT_SECRET（≥32 字节；可用 openssl rand -base64 48 生成）
docker compose up -d --build
docker compose ps        # 等 mysql、backend、frontend 三个服务都变成 healthy
```

浏览器打开 <http://localhost:8088>，用 **`admin / 123456`** 登录。其余演示账号（图书管理员 `librarian01`、读者 `reader001`–`reader004`，口令同为 `123456`）见 [docs/从零开始运行手册](docs/从零开始运行手册.md) §6.1。

- **首次构建要联网**：拉取基础镜像并构建前后端，视网络约 3–10 分钟；MySQL 首次初始化并导入演示数据约 1–2 分钟，这期间状态会先显示 `health: starting`。
- **访问端口**：由 `.env` 的 `WEB_PORT` 控制（默认 8088）。Windows 上若 8088 落在系统保留端口段，改成 9088 等再 `docker compose up -d` 即可。
- **只暴露前端**：MySQL 3306 与后端 8080 只在容器网络内，不映射到宿主机；首次建卷自动导入 `docs/04_数据库设计.sql`。
- **停止与重置**：`docker compose down` 停止并保留数据卷；`docker compose down -v` 会同时清空 MySQL 数据卷与上传卷，下次启动重新导入演示数据。
- 拉镜像慢、端口占用、`.env` 报错、初始化慢等排查见 [docs/从零开始运行手册](docs/从零开始运行手册.md) §8 与 [docs/14 运维与故障处置手册](docs/14_运维与故障处置手册.md)。

> **演示账号 `admin / 123456` 与其余演示账号仅用于本地体验；系统没有首次登录强制改密。** 任何可被他人访问的部署，上生产前必须：
>
> 1. 在 `.env` 里换成强口令与随机 `JWT_SECRET`（≥32 字节）；`.env` 不入库、不外发；
> 2. 登录后立即修改 `admin` 密码，冻结 / 停用不需要的演示账号；确认生产构建未开启演示账号快捷登录（`VITE_DEMO_QUICK_LOGIN=false`，生产构建默认关闭）；
> 3. 在前面加 HTTPS 反向代理，不要直接暴露 3306 / 8080；接口文档保持默认关闭（`APP_API_DOCS_ENABLED=false`）。
>
> 检查单见 [SECURITY.md](SECURITY.md) 与 [docs/17 定制指南](docs/17_定制指南.md) §7；容器细节见 [deploy/docker/README.md](deploy/docker/README.md)。

### 本地开发运行

前置：**JDK 21**、**Maven 3.8+**、**Node.js 22.13+**、**MySQL 8.0**（外加 `mysql` 客户端）。

```bash
# 1) 导入数据库（建库 + 10 张表 + 演示数据；会先删掉 library_db 的旧表，已有数据不要重复执行）
mysql -u root -p --default-character-set=utf8mb4 < docs/04_数据库设计.sql

# 2) 构建并启动后端（端口 8080；DB_PASSWORD 与 JWT_SECRET 必填，JWT_SECRET ≥ 32 字节）
cd backend
mvn clean package -DskipTests
export DB_USERNAME=root
export DB_PASSWORD=你的MySQL口令
export JWT_SECRET=至少32字节的随机字符串
java -jar target/libms-backend-1.0.0.jar

# 3) 回到项目根，另开一个终端启动前端（端口 5173）
cd frontend
npm ci
npm run dev
```

浏览器打开 <http://localhost:5173>（或 <http://127.0.0.1:5173>）。上面是 bash / Git Bash 写法；Windows PowerShell 不支持 `<` 输入重定向，导入数据库改用 `cmd /c "mysql -u root -p --default-character-set=utf8mb4 < docs\04_数据库设计.sql"`，环境变量改用 `$env:DB_PASSWORD="..."` 这类写法；改代码时也可以用 `mvn spring-boot:run`。完整步骤、环境变量三套写法与排障见 [docs/从零开始运行手册](docs/从零开始运行手册.md) §5（导库见 §5.2.2）。

**Windows 一键启动**：双击项目根的 `一键启动.bat` 可省去开两个终端（**仅限本地体验**）。它读取同目录的 `.env.local`（已被 `.gitignore` 排除，不入库）：首次运行找不到 `.env.local` 且未设 `DB_PASSWORD` 时，会先用内置的本地默认口令并当场生成随机 `JWT_SECRET`，再写入 `.env.local` 方便下次复用；**请把 `.env.local` 里的 `DB_PASSWORD` 改成你自己的 MySQL 口令**。数据库为空时用 `一键启动.bat --seed` 导入脚本；`一键启动.bat --check` 只检查 MySQL 连接与库内数据、不启动服务；前提同样是后端 jar 已构建、前端依赖已安装。

### 常用配置（`.env` / 环境变量）

| 变量 | 说明 | 默认 / 要求 | 适用 |
|---|---|---|---|
| `DB_USERNAME` / `DB_PASSWORD` | 后端的 MySQL 账号与口令 | `DB_USERNAME` 默认 `root`；`DB_PASSWORD` 无默认值，缺失即启动失败 | 本地后端（Docker 下由 compose 从 `MYSQL_USER` / `MYSQL_PASSWORD` 派生，写进 `.env` 的 `DB_*` 不生效） |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 本地后端连接的数据库地址与库名 | `localhost` / `3306` / `library_db` | 本地后端（Docker 下固定为服务名 `mysql`、端口 `3306`，库名取 `MYSQL_DATABASE`） |
| `JWT_SECRET` | JWT 签名密钥 | 无默认值；缺失或短于 32 字节启动失败（刻意的 fail-fast） | 两者 |
| `JWT_EXPIRE` | 令牌有效期（毫秒） | `86400000`（24 小时） | 两者 |
| `MYSQL_ROOT_PASSWORD` / `MYSQL_PASSWORD` / `MYSQL_USER` | 容器内 MySQL 的 root 口令与应用账号 | 前两项 Docker 部署必填；`MYSQL_USER` 默认 `libms` | Docker `.env` |
| `MYSQL_DATABASE` | 容器库名（同时作为后端的 `DB_NAME`） | `library_db`（**必须保持**，`docs/04_数据库设计.sql` 写死了库名） | Docker `.env` |
| `WEB_PORT` | Docker 对外访问端口（只发布前端） | `8088` | Docker `.env` |
| `LIBMS_RULES_*` / `--libms.rules.*` | 5 项借阅规则：借期 / 续借 / 默认可借上限 / 日罚金 / 预约取书保留 | `30` / `30` / `5` / `0.5` / `7` | 本地后端；Docker 需在 compose 的 `backend.environment` 补映射，或改用 `--libms.rules.*` 启动参数 |
| `APP_API_DOCS_ENABLED` | 是否开放 `/doc.html`、`/v3/api-docs`；Docker 下由容器 Nginx 固定拦截这些路径，仅本地直连后端时有效 | `false` | 两者（Docker 下仅容器网络内调试可用） |
| `MAIL_ENABLED` 与 `MAIL_*` | 邮件通道（compose 转发 `MAIL_ENABLED` 与 `MAIL_FROM`、`MAIL_HOST`、`MAIL_PORT`、`MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_SMTP_AUTH`、`MAIL_STARTTLS` 共 8 项；`MAIL_MAX_ATTEMPTS` 等重试参数未转发） | `false`（默认关闭，站内通知照常） | 两者（仅上述 8 项） |
| `CORS_ALLOWED_ORIGIN` | 允许的前端来源（逗号分隔） | 本地默认 `http://localhost:5173,http://127.0.0.1:5173`；compose 按 `WEB_PORT` 生成 | 两者 |
| `APP_TRUST_FORWARDED_HEADER` | 是否信任反代写入的 `X-Forwarded-For` | 直连 `false`；compose 默认 `true` | 两者 |
| `FILE_UPLOAD_DIR` | 封面上传目录 | 相对启动目录 `./upload`；容器内固定 `/app/upload`（卷 `backend-upload`） | 本地后端；Docker 需在 compose 的 `backend.environment` 补映射 |

**注意适用范围**：`deploy/docker/.env` 只用于 compose 的变量替换，`deploy/docker/docker-compose.yml` 的 `backend.environment` 只转发其中明确列出的键——`DB_HOST`、`DB_PORT`、`DB_NAME`、`DB_USERNAME`、`DB_PASSWORD`（容器内地址与端口固定为 `mysql` / `3306`，库名与账号口令由 `MYSQL_*` 派生）、`JWT_SECRET`、`JWT_EXPIRE`、`CORS_ALLOWED_ORIGIN`、`TZ` 以及 `APP_TRUST_FORWARDED_HEADER`、`APP_API_DOCS_ENABLED`、`MAIL_ENABLED` 和 7 个 SMTP `MAIL_*`；`.env` 不会整体注入容器。`LIBMS_RULES_*`、`FILE_UPLOAD_DIR` 以及其他未列出的变量写进 `.env` 不会生效：按 [deploy/docker/README.md](deploy/docker/README.md) 的「哪些变量能传进容器」在 compose 的 `backend.environment` 下补同名映射（规则也可通过 `command` 追加 `--libms.rules.*` 启动参数），再执行 `docker compose up -d` 重建 backend。`DB_HOST` / `DB_PORT` / `DB_NAME` 与 `DB_USERNAME` / `DB_PASSWORD` 只在本地直接启动后端时直接生效；Docker 下数据库地址固定为服务名 `mysql`，库名、账号与口令由 `MYSQL_DATABASE` / `MYSQL_USER` / `MYSQL_PASSWORD` 决定。规则配置链路与容器注意事项见 [docs/17 定制指南](docs/17_定制指南.md) §1.1 与 §4。

更全的配置键、改法、默认值与影响面见 [docs/17 定制指南](docs/17_定制指南.md) §4 与 [docs/从零开始运行手册](docs/从零开始运行手册.md) §9.3（`.env` 逐项说明见 [deploy/docker/README.md](deploy/docker/README.md)）。

## 能做什么

按现行实现整理；接口约定见 [docs/07 前后端联调说明](docs/07_前后端联调说明.md)，业务流程与规则见 [docs/03 需求分析与业务流程](docs/03_需求分析与业务流程.md)，范围边界见 [docs/02 系统定义与范围](docs/02_系统定义与功能规划.md)。

| 模块 | 能做什么 | 边界 / 默认 |
|---|---|---|
| 图书档案 | 分类 / 出版社 / 图书维护；封面上传（单张 ≤2MB，jpg/jpeg/png/webp/gif）；Excel 模板下载 + 批量导入（≤5000 行 / 5MB，失败行返回行号与原因）；图书检索（书名 / 作者 / ISBN / 分类 / 仅看有库存 / 按热度）与图书详情 | 逻辑删除；在借或有有效预约的图书不可删；封面存本地 `upload/`，备份时别漏；导入同步执行，超限请拆文件 |
| 读者与账号 | 系统管理员 / 图书管理员 / 读者三类角色；读者自助注册（固定读者角色、证号系统生成、注册限流）；按人设置可借上限、最大未缴罚金、借阅证有效期、通知邮箱；启用 / 冻结、重置密码；个人中心 | 删除用户仅 API 且有护栏（不能删自己、不能删最后一名可用系统管理员、有在借或未缴罚金者禁删）；注册限流：单 IP 5 次/60 分钟 + 全站 200 次/60 分钟（进程内）；无短信验证码、邮箱激活或自助找回密码 |
| 借还办理 | 借书、还书、续借（读者本人或图书管理员 / 系统管理员代办）；并发防超借；逾期罚金自动结算（逾期天数 × 日罚金）；破损 / 遗失赔偿登记；罚金标记已缴 | 不接在线支付，罚金线下收缴；逾期罚金在还书时一次结算、不逐日累加；已有借阅的应还日期不随规则改动重算；每册仅续借 1 次，逾期或该书有排队 / 待取预约时不可续借 |
| 预约排队 | 读者预约；有可借副本且无人排队时直接进入待取，否则排队取号；到书待取保留 7 天；过期自动扫描（每 5 分钟）并支持系统管理员手动触发；还书 / 借书 / 续借 / 冻结 / 删除时联动顺延或取消 | 同一读者最多 5 个有效预约（代码常量，不进配置）；待取书不扣库存（页面按“可借数 = `stock` − 待取数”展示）；后端不提供改排号或插队接口 |
| 公告管理 | 发布公告（发布人记当前账号）、编辑、发布 / 撤回切换、删除；公告页三角色共用：系统管理员管理全部公告（含已撤回），图书管理员可发布并查看已发布公告，读者只读已发布公告 | 4 个接口（`GET /notices` 全角色，`POST /notices` 系统管理员 + 图书管理员，`PUT` / `DELETE` 仅系统管理员）；逻辑删除；无草稿箱、定时发布、附件或富文本（正文为纯文本） |
| 检索与报表 | 找书与图书详情；系统管理员数据总览（图书种数 / 总册数 / 在借 / 读者 / 今日借出 / 今日归还）、近 12 个月借阅趋势、分类借阅占比、借阅 TOP10；Excel 报表导出（4 个 sheet：汇总 / 借阅明细 / 罚金明细 / 热门图书） | 报表与巡检仅系统管理员可见；导出明细 ≤20000 行、日期跨度 ≤366 天，超限直接拒绝；固定看板与固定报表，不做自助 BI；统计基准日期由 Java 传入，不依赖数据库当前时间 |
| 站内通知与邮件 | 6 类站内通知（预约到书 / 临近到期 / 逾期催还 / 未缴罚金 / 借阅证将到期 / 注册欢迎）；消息中心（读者侧边栏 + 顶栏铃铛未读数）；邮件 outbox（`notification` 表兼发件箱，条件认领发送、失败按 1/5/30/120/360 分钟退避重试，最多 5 次） | **邮件默认关闭**（`MAIL_ENABLED=false`），站内通知照常；邮件语义“至少一次”，极端情况可能重复一封；提醒扫描默认每天 08:00，系统管理员可手动触发 `POST /notifications/scan`；无短信、微信或 App 推送 |
| 数据一致性巡检 | 10 条规则 / 14 项检查：库存自洽、在借数、借阅与归还状态、罚金归属与金额、已赔偿联动、软删可见性等；同一个只读事务一次跑完；`POST /audit/run` 执行、`GET /audit/rules` 查看规则清单；结果写入响应与 `DATA_AUDIT` 操作日志 | **只检测定位、不自动改数据**，报告不持久化；规则固定在后端，接口不接受任何参数 / SQL / 表名；仅系统管理员可调；不是通用数据库体检或安全扫描 |
| 规则配置 | 5 项借阅规则集中在 `libms.rules.*`：借期 30 天、续借 30 天、默认可借上限 5 册、日罚金 0.5 元、预约取书保留 7 天；借还业务、注册欢迎文案、巡检 R8 与前端关键展示（`GET /rule/config` → `useRuleConfig`）共用同一份配置 | 没有在线改规则后台，改配置 / 环境变量后重启生效；`/rule/config` 只返回 4 项（不含保留天数）；同一读者有效预约上限 5、罚金类型等是代码常量；测试断言与部分前端兜底仍写死默认值，改出厂默认值要同步 |
| 安全 | JWT 放在 `token` 请求头（默认 24 小时）、BCrypt 存储口令、密码指纹（改密或重置后旧令牌在下一次请求校验时失效）、服务端登出（内存黑名单）、登录失败计数保护（10 分钟窗口失败达到 5 次后冻结失败计数 10 分钟；冻结期内错误口令仍执行 BCrypt 校验并被拒、不再累计并记 LOGIN_FAIL_FROZEN 审计，正确口令仍可登录；不提供请求级限流或强制登录阻断）、注册限流、`@RequireRole` 默认拒绝、接口文档默认关闭、请求体与上传上限、操作日志 | 黑名单、失败计数、注册限流均为**单实例进程内**状态，重启清空；无刷新令牌、多因素认证或短信验证码；演示账号与初始口令公开，公开部署前必须修改 |

## 关键设计一屏速览

每条只给结论和入口，完整来龙去脉在对应文档：

- **借还防超借**：数据库条件更新同时约束库存（`stock > 0`）与读者额度（`borrowed_count < borrow_limit`），并发抢最后一册最多 1 笔成功；还书时图书或读者已被逻辑删除、回补 0 行则抛业务异常回滚整笔，不假成功。借书、还书、续借、预约与图书更新等写事务使用 **READ COMMITTED** 并固定锁序，避免跨书死锁。→ [docs/05 设计文档总览](docs/05_设计文档总览.md) §4.3、[docs/24 工程质量与验证实录](docs/24_工程质量与验证实录.md) §3.1–§3.2
- **数据一致性巡检**：10 条规则 / 14 项检查在同一个只读事务里跑完，**只检测定位、不自动改数据**；规则由后端固定并注册化，R8 的罚金单价与业务同源；`POST /audit/run`、`GET /audit/rules` 仅系统管理员可调。→ [docs/05 设计文档总览](docs/05_设计文档总览.md) §4.6、[docs/24 工程质量与验证实录](docs/24_工程质量与验证实录.md) §3.3
- **写穿统计计数**：借书 / 还书 / 赔偿在事务提交后以 O(1) 更新进程内精确计数，`/stats/overview` 的在借 / 今日借出 / 今日归还、`/stats/trend` 等读路径直接取数，不再每次按历史流水重算；启动 / 重启重建、约 30 秒对账、约 60 秒空闲全量重算兜底。**只适用于单实例**；不改变 `MAX(id)` 的外部改库只在空闲重算时收敛。→ [docs/22 性能口径与压测指南](docs/22_性能口径与压测指南.md) §5.3、[docs/16 架构与代码导览](docs/16_架构与代码导览.md) §2.6
- **规则配置**：`application.yml` 的 `libms.rules.*` → `RuleProperties` → 借还业务与巡检 R8 同源；`GET /rule/config` → 前端 `useRuleConfig`，把借期、续借、额度、日罚金带进确认条、续借文案与读者卡等展示；默认 **30 / 30 / 5 / 0.5 / 7**。测试断言与部分前端兜底仍写死默认值，改出厂默认值要同步。→ [docs/17 定制指南](docs/17_定制指南.md)
- **通知 / 邮件 outbox**：`notification` 表兼作站内通知与邮件发件箱；`dedup_key` 唯一索引保证幂等，即时事件在业务事务提交后落库、扫描兜底补齐；邮件按条件认领发送、失败退避重试，**默认关闭**（`MAIL_ENABLED=false`）。→ [docs/05 设计文档总览](docs/05_设计文档总览.md) §4.9、[docs/16 架构与代码导览](docs/16_架构与代码导览.md) §2.4
- **安全**：JWT 放在 `token` 请求头（默认 24 小时）+ BCrypt + 密码指纹（改密 / 重置后旧令牌在下一次请求校验时失效）+ `@RequireRole` 默认拒绝 + 登录失败计数保护（失败计数冻结） / 注册限流 + 服务端登出（单实例内存黑名单）；接口文档默认关闭、请求体与上传有上限。→ [SECURITY.md](SECURITY.md)、[docs/24 工程质量与验证实录](docs/24_工程质量与验证实录.md) §3.6、[docs/05 设计文档总览](docs/05_设计文档总览.md) §4.10

## 质量怎么证明

| 层 | 规模 | 说明 |
|---|---|---|
| 后端 JUnit | **170 项 / 25 个测试类** | 50 项纯逻辑（不连数据库）+ 120 项集成（连独立库 `library_db_junit`，不碰演示库 `library_db`） |
| 前端 Vitest | **56 项 / 11 个文件** | 公共封装、规则配置、借还 / 还书流程、确认条、读者卡片与页面接线 |
| Python 黑盒回归 | **20 套件 612 项** | 后端 501 + 浏览器 74 + UI 一致性 37；需 `LIBMS_TEST_DB=library_db_test`，后端连 `library_db_test`，浏览器套件需前端 5173 |
| 专项套件（单列） | **4 套件 65 项** | `fix_verify_20261023` 35 / `cover_test` 9 / `gap_guard_test` 12 / `browser_fix_ui` 9（仅 `--browser`） |
| 邮件通道集成（单列） | **14 项** | `test/mail/run_mail_test.py`，自起临时库 `library_db_mailtest` + 假 SMTP，结束清理 |
| CI（两个 job）与 Docker 构建 | 构建与结构断言 + 全量回归（含 UI 一致性） | CI 的「构建与结构断言」跑 JUnit、lint、Vitest、build、结构检查；「全量回归（含 UI 一致性）」跑 `run_all.py --browser`；Docker workflow 只构建并推送镜像，**不跑测试** |
| 结构检查 | **15 / 60 / 17 / 10 + `waitForTimeout` 0** | `python test/ci_structure_check.py` 校验 15 控制器 / 60 接口 / 17 页面 / 10 表，并静态禁止浏览器脚本使用 `waitForTimeout` |

最常用的三组命令（详细前置、单套件与参数见 [docs/18 开发与测试导览](docs/18_开发与测试导览.md) §3–§4）：

```bash
# 前端三件套（在 frontend/ 下；首次先 npm ci；逐行执行，Windows PowerShell 5.1 不支持 &&）
npm run lint:check
npm run test:unit
npm run build

# 后端 JUnit 170 项（在 backend/ 下；集成测试需本机 MySQL）
mvn -B test

# 全量黑盒回归（bash / Git Bash 写法；Windows PowerShell 先设 $env:LIBMS_TEST_DB="library_db_test" 与 $env:PYTHONIOENCODING="utf-8" 再执行 python test/run_all.py --browser；先按 docs/18 §4 起好连 library_db_test 的 8080 后端与 5173 前端）
LIBMS_TEST_DB=library_db_test PYTHONIOENCODING=utf-8 python test/run_all.py --browser
```

**都可在 [docs/18](docs/18_开发与测试导览.md) 复跑。** 每项关键机制对应哪次验证、边界在哪、哪些没测过，见 [docs/24 工程质量与验证实录](docs/24_工程质量与验证实录.md)。

## 性能与容量

**2026-12-21 复测（当前交付版本 Spring Boot 3.5.16，v1.1.7 正式镜像内 jar；现行）**：这一轮把此前未在当前版本重跑的压测补齐了——核心接口响应（7 项均值 19.16–85.46 ms，全部低于 500 ms）、50 并发请求（并发 10 与 50 两档共 2,400 次，0 错误）、M 档只读轻/中载（开发机与 Docker 2C2G/2C4G/4C8G 四环境 0 错误，整体与逐接口 P95 均在线内）、限额档短时写负载（6 次 0 错误且在线内）、四环境 30 分钟写混合/罚金赔偿浸泡（10 次运行全部 0 错误）全部补测；根路径登录页首屏与 S/M/L 巡检端到端耗时也换成了当前版本读数。**但十次浸泡中有两次未达严格漂移线：开发机罚金/赔偿首轮与复测轮的后段 P95 分别比前段高 0.37 ms 与 0.55 ms、吞吐后段下降 1.1% / 4.1%，按既有「ΔP95 为负」口径判未通过；其余 8 次（写混合 5 次 + Docker 三档罚金/赔偿 3 次）通过。** 下面主表与 [docs/22 §1.1](docs/22_性能口径与压测指南.md) 是同一组数据、同一口径：

| 负载（`run_perf.py` 开关） | 环境 · 数据 | 总请求 | 错误 | 吞吐 req/s | p95 ms | Δp95 ms | 判定 |
|---|---|---:|---:|---:|---:|---:|---|
| `--writes`：借→续借→还（12）+ 预约→取消（8） | 开发机 C · M 档（首轮） | 2,999,945 | 0 | 1666.58 | 17.57 | −1.63 | 通过 |
| `--writes` 写混合 | 开发机 C · M 档（复测轮） | 3,037,082 | 0 | 1687.23 | 17.14 | −1.14 | 通过 |
| `--writes-fines`：借→赔偿登记→缴款→补回库存（20） | 开发机 C · M 档（首轮） | 3,372,822 | 0 | 1873.56 | 16.62 | +0.37 | **未达线** |
| `--writes-fines` 罚金/赔偿 | 开发机 C · M 档（复测轮） | 3,283,206 | 0 | 1823.88 | 17.14 | +0.55 | **未达线** |
| `--writes` 写混合 | Docker 2C2G 限额模拟 · M 档 | 541,562 | 0 | 300.83 | 102.18 | −5.68 | 通过 |
| `--writes` 写混合 | Docker 2C4G 限额模拟 · M 档 | 532,627 | 0 | 295.85 | 102.57 | −7.64 | 通过 |
| `--writes` 写混合 | Docker 4C8G 限额模拟 · M 档 | 1,016,939 | 0 | 564.90 | 77.73 | −6.95 | 通过 |
| `--writes-fines` 罚金/赔偿 | Docker 2C2G 限额模拟 · M 档 | 589,760 | 0 | 327.60 | 102.91 | −8.44 | 通过 |
| `--writes-fines` 罚金/赔偿 | Docker 2C4G 限额模拟 · M 档 | 596,093 | 0 | 331.12 | 102.45 | −6.38 | 通过 |
| `--writes-fines` 罚金/赔偿 | Docker 4C8G 限额模拟 · M 档 | 1,194,413 | 0 | 663.50 | 74.30 | −6.84 | 通过 |

- **前提**：十行均为 **M 档**（5,000 书 / 2,002 用户 / 50,000 借阅 / 200,000 条 `operation_log`）、**30 分钟、20 并发、读:写 80:20** 的 soak。`p95` 是 95% 成功请求不超过的耗时；`Δp95` 是后段（21–30 分钟）减前段（0–9 分钟）的 p95，**负值表示延迟没有持续上扬**。开发机为无限额主机（release jar + 主机 MySQL 8.0.43）；Docker 三档是同机 cgroup 限额模拟（mysql/backend 各 1/1/2 CPU，缓冲池 512M/1024M/2048M，`-Xmx512m/1024m/2048m`，容器内 MySQL 8.0.46、Java 21.0.13.1），**不是真实低配云主机**；每轮新卷/重新造数。
- **判定**：错误率十次均 0%（线 ≤0.5%）。写混合五次与 Docker 三档罚金/赔偿的 Δp95 全为负、后段平均延迟更低且吞吐不降，通过；**开发机罚金/赔偿两轮 Δp95、Δ平均与吞吐三项均朝不利方向（+0.37 / +0.55 ms；+0.12 / +0.46 ms；−19.9 / −76.2 req/s），未达严格漂移线，根因未定位**；其绝对 P95 仍只有 16.62 / 17.14 ms。不能把这一项写成“全部通过”。
- **库账与一致性**：四类写负载的前后行数/库存/读者在借数均对得上（含预检 1 轮）；开发机复测轮写混合与罚金/赔偿结束时统计一致性均 8/8，开发机四次短时写负载也均 8/8；首轮两轮只做了前后库账快照、未做接口对账。明细与脚注见 [docs/22 §1.1、§8 末](docs/22_性能口径与压测指南.md)；本轮原始记录由作者本地留存，不随公开仓库发布。

**其他已测结论**（其他负载或其他时点的读数，主表通过或未通过都不能覆盖它们）：

| 项目（前提） | 读数 | 说明 |
|---|---|---|
| 只读轻载 / 中载（当前版本 3.5.16，2026-12-21，M 档，每档单次） | 轻载 P95（ms）：开发机 18.29 / 2C2G 100.41 / 2C4G 100.79 / 4C8G 68.00；中载：33.20 / 206.25 / 213.16 / 97.70 | 8 次运行全部 0 错误，整体与逐接口 P95 均在线内；Docker 为同机限额模拟 |
| 限额档短时写负载 `--writes`（当前版本，2026-12-21，每档 light 8/30s 后同栈 medium 40/60s，六次各一次） | 整体 P95 light / medium（ms）：2C2G 105.11 / 302.31，2C4G 106.09 / 301.42，4C8G 76.17 / 123.37；`/stats/overview` P95 light 100.23 / 99.74 / 71.54、medium 389.92 / 362.21 / 170.09；五写端点最大 P95 light 193.06、medium 294.03 ms | 六次 0 错误且全部在线内（轻载整体 ≤200、中载整体 ≤500，写端点 ≤300 / ≤800）；冷启动直接跑 40 并发 60 s 的 2C2G/2C4G 诊断值 503.73 / 505.66 ms 未计入达标结论，见 docs/22 §8 末 |
| 开发机短时写负载（当前版本，2026-12-21，M 档） | 写混合 light/medium P95 29.43 / 41.64 ms；罚金/赔偿 light/medium P95 28.72 / 43.44 ms | 四次 0 错误，每次结束统计一致性 8/8 |
| 根路径登录页首屏（当前版本 + 当前生产构建，2026-12-21，headless Chromium 151，冷/热各 5 样本，静态服务器） | 冷缓存 FCP/LCP 中位 96 / 96 ms（最大 1,032 ms）；热缓存中位 20 / 20 ms（最大 56 ms） | 中位与最大均 ≤2.5 s 设计目标；不等于真实低配机或真实 Chrome/Edge |
| 登录后代表页首屏（当前交付版 3.5.16 + 当前构建，开发机 headless Chromium 151，1440×900，M 档 `library_db_perf`，冷/热各 5 样本，2026-12-20 晚） | 数据总览 `/dashboard`：冷 LCP 中位 512 ms / 数据就绪 633.6 ms（最大 798.7），热 300 / 271.3 ms（最大 311）；读者找书 `/book-search`：冷 436 / 373.6 ms（最大 760.5），热 292 / 482.7 ms（最大 516） | 两个代表页的样本均 ≤2.5 s；仅覆盖这两页，不代表全部页面，也不等同于真实低配机或真实 Chrome/Edge |
| 巡检端到端 `POST /audit/run`（当前版本，2026-12-21，开发机；各热身 1 次+测 3 次） | S（`library_db_test` 种子）24.3 / 49.7 / 23.4 ms，中位 24.3；M（`library_db_perf`）241.4 / 185.3 / 251.8 ms，中位 241.4；L（20,000 书 / 5,002 用户 / 100,000 借阅 / 500,000 日志）527.3 / 567.9 / 531.1 ms，中位 531.1 | 均 10 规则 / 14 检查 / 14 通过 / 0 异常，对照 S ≤1 s / M ≤3 s / L ≤10 s 达标 |
| 只读轻载 / 中载（历史性能环境 3.2.5，2026-12-17） | 轻载 p95：开发机 48.05 / 2C2G 107.68 / 2C4G 104.87 / 4C8G 70.89 ms；中载 p95：100.84 / 502.29 / 503.86 / 292.79 ms | 历史读数；中载 2C2G / 2C4G 曾略超 500 ms，2026-12-21 当前版本补测未复现；跨版本整包对照，不归因单一优化 |
| 只读 30 分钟 soak（开发机 C，M 档，20 并发，2026-12-17） | 1,156,419 请求 / 0 错误 / 642.39 req/s / p95 61.99 ms | 历史只读 soak，当前版本未重跑；不能替代带写混合 soak |
| 2026-12-18 历史性能环境 30 分钟浸泡（3.2.5） | 当时开发机写混合 2,433,998 / 0 / 1352.04 rps / P95 21.96 ms / Δp95 −0.90；罚金赔偿 2,984,380 / 0 / 1657.80 / 18.86 / −0.39；Docker 三档写混合均 0 错误且 Δp95 为负 | 历史时点结论“当时通过”不回改；不作为当前版本证据，当前复测见上表 |

**已知边界**：未在真实低配云主机或第二台真机上复测（Docker 三档只是同机 cgroup 限额模拟，负载端与后端同机）；最长只跑 30 分钟 soak，没有小时级长稳；开发机罚金/赔偿两轮在 30 分钟内出现轻度后段上扬，根因未定位，未采 JVM GC/InnoDB/连接池内部指标；Docker 写混合 soak 的资源采样 CSV 被执行后续短时运行的旧命名覆盖（指标不受影响，2C2G 仅留少量观察值），短时写负载冷启动单跑仅作诊断；所有短时与 Docker 均为单次运行，开发机 30 分钟两模式各复测一次；根路径首屏只测当前生产构建经静态服务器提供的登录页、无网络节流/低端设备模拟，登录后只测两个代表页，均不等同真实 Chrome/Edge 或低配机；邮件默认关闭，真实 SMTP 送达未测；当前为单实例，进程内状态不跨实例共享。
历史时点结论不回改：更早的 2026-10-24 单次基线见 [docs/22](docs/22_性能口径与压测指南.md) §6，2026-12-17 至 12-18 各轮实测（含当时各轮原始结论与未达线轮次）见 §8。完整通过线、环境档位、统计计数口径与复跑命令都在 [docs/22 性能口径与压测指南](docs/22_性能口径与压测指南.md)；容量档位与什么时候才需要升级见 [docs/23 架构选择与演进路线](docs/23_架构选择与演进路线.md)。

## 想改点什么 / 文档地图

- **[docs/17 定制指南](docs/17_定制指南.md)**：改借期、续借天数、默认可借上限、日罚金、预约保留天数、品牌 / 文案、种子数据——按配置键、文件与步骤给出改动入口、会把哪些地方一起带动、哪些不会自动跟，以及改完要跑的测试。
- **[docs/20 加一个新模块](docs/20_如何新增一个模块.md)**：以“捐赠记录”为完整示例，走完新增一个普通 CRUD 模块（建表、后端、前端、路由、测试、文档）的 10 步。
- **[docs/21 扩展点地图](docs/21_扩展点地图.md)**：加字段、加通知类型、加巡检规则、加报表、加页面、改业务写路径（借阅、库存、罚金、预约等）分别要动哪里、要同步检查什么，以及最容易漏的联动与测试。
- **[docs/16 架构与代码导览](docs/16_架构与代码导览.md)**：模块图、一条请求的完整旅程、后端 / 前端地图、五条关键链路、按任务读代码路线。

完整索引见 [docs/README.md](docs/README.md)。常用入口：

| 文档 | 内容 |
|---|---|
| [docs/从零开始运行手册.md](docs/从零开始运行手册.md) | 从安装 Docker 或本地环境到登录的完整步骤、演示账号、排障与速查 |
| [docs/14_运维与故障处置手册.md](docs/14_运维与故障处置手册.md) | 备份 / 恢复、误删找回、换机迁移、忘记系统管理员密码、故障对照 |
| [docs/16_架构与代码导览.md](docs/16_架构与代码导览.md) · [docs/18_开发与测试导览.md](docs/18_开发与测试导览.md) | 代码结构、请求链路；测试分层、最短反馈环、全量回归怎么跑 |
| [docs/17_定制指南.md](docs/17_定制指南.md) · [docs/20_如何新增一个模块.md](docs/20_如何新增一个模块.md) · [docs/21_扩展点地图.md](docs/21_扩展点地图.md) | 改规则 / 品牌 / 种子数据；加模块；扩展点地图 |
| [docs/19_升级与迁移.md](docs/19_升级与迁移.md) | 版本升级、`deploy/sql/` 迁移补丁、回滚、依赖基线 |
| [docs/22_性能口径与压测指南.md](docs/22_性能口径与压测指南.md) · [docs/23_架构选择与演进路线.md](docs/23_架构选择与演进路线.md) · [docs/24_工程质量与验证实录.md](docs/24_工程质量与验证实录.md) | 性能现行结论与复跑；为什么不做微服务与演进边界；每项质量结论靠什么证明、边界在哪 |
| [docs/05_设计文档总览.md](docs/05_设计文档总览.md) · [docs/02_系统定义与功能规划.md](docs/02_系统定义与功能规划.md) · [docs/03_需求分析与业务流程.md](docs/03_需求分析与业务流程.md) · [docs/04_数据库设计.md](docs/04_数据库设计.md) · [docs/06_UI风格设计文档.md](docs/06_UI风格设计文档.md) · [docs/07_前后端联调说明.md](docs/07_前后端联调说明.md) | 总体设计与关键机制、范围边界、角色与业务流程、10 张表与约束、界面规范、接口约定 |
| [deploy/docker/README.md](deploy/docker/README.md) · [deploy/部署说明.md](deploy/部署说明.md) · [test/README.md](test/README.md) | 容器部署细节、完整部署手册、测试目录说明 |
| [CONTRIBUTING.md](CONTRIBUTING.md) · [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) · [SECURITY.md](SECURITY.md) · [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) | 参与开发、行为准则、安全报告与部署方责任、第三方许可清单 |

## 目录结构

```text
backend/      Spring Boot 3 后端（controller / service / mapper / entity / dto / vo / audit / stats / config …）
frontend/     Vue 3 前端（views / components / api / router / stores / composables / utils）
deploy/       部署文档、Nginx 配置、启停 / 备份 / 清理脚本、Docker Compose（deploy/docker/）、SQL 升级补丁（deploy/sql/）
docs/         使用 / 开发 / 定制 / 运维 / 架构 / 性能 / 质量文档；建库脚本 docs/04_数据库设计.sql
test/         Python 回归套件、Playwright 浏览器测试、性能脚本、测试夹具与说明
一键启动.bat  Windows 本地演示用一键启动（需本机 JDK 21 / Node 22.13+ / MySQL 8）
```

## 项目状态与维护声明

- 本项目为个人维护的开源项目，当前版本见 [GitHub Releases](https://github.com/ruisen123/library-management-system/releases)。
- **这是一个个人维护的项目，不承诺长期维护**：不提供 SLA、不保证响应时间、不保证每个 Issue/PR 都会被处理，也不提供商业支持或公共在线演示；是否处理、何时处理由维护者视情况自行决定。
- 使用本软件产生的任何后果由部署 / 使用方自行承担（详见 [LICENSE](LICENSE) 与 [SECURITY.md](SECURITY.md)）。公开或生产使用前请完成上文的安全事项。

## AI 辅助声明

项目开发过程中使用过 AI 编程助手（辅助编写代码、测试与文档）；所有内容均经作者审阅、实测并对许可合规负责，未复制第三方受版权保护的代码。

## 许可

- **本项目自有代码、脚本、文档与测试**：MIT，见 [LICENSE](LICENSE)。
- **第三方依赖与示例素材**：分别适用其各自许可（含 Apache-2.0、MIT、BSD-3-Clause、EPL、MulanPSL-2.0、GPLv2 + FOSS Exception 等），清单与全文见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `third-party-licenses/`。
- 仓库内的示例封面（`frontend/public/covers/*.jpg`）是用 CC0 / 公有领域底图自制的演示图（来源见 [frontend/public/covers/ATTRIBUTION.md](frontend/public/covers/ATTRIBUTION.md)），**不是**出版社真实封面；替换自有封面时请确保有权使用。**整个仓库 / 交付包不应被表述为“单一 MIT”。**

# LibMS 容器化部署（deploy/docker）

> **安全提示**：`deploy/docker` 目录下的 `.env` 不入库、不外发；首次运行前复制 `.env.example` 为 `.env`，填入自己的口令与 JWT 密钥（`.env` 已在 `.gitignore` 中）。不要把生产 `.env` 放进交付包或发给别人。

一条命令拉起 MySQL + 后端 + 前端：`docker compose up -d --build`，浏览器访问 `http://localhost:8088`（默认端口，默认账号 `admin` / `123456` 仅供本地体验）。容器化部署是本系统提供的可选单机部署方式，适合希望减少环境配置、快速搭建整套系统的场景；手工部署与数据库补丁见 [deploy/部署说明.md](../部署说明.md)，第一次本地运行见 [docs/从零开始运行手册.md](../../docs/从零开始运行手册.md)。

## 前置

- Docker Engine 或 Docker Desktop（Windows 需已启动守护进程；`docker info` 能返回 Server Version），以及可用的 Compose v2（`docker compose version`）；
- 首次构建需联网拉取基础镜像（`mysql:8.0`、`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`、`node:22-alpine`、`nginx:1.27-alpine`）和 Maven / npm 依赖；网络慢时首次构建耗时较长；
- 默认使用宿主端口 8088；若端口被占用或落在 Windows 保留端口段，按下文「Windows 保留端口」换 `WEB_PORT`。

## 启动步骤

```bash
cd deploy/docker
cp .env.example .env      # 至少填 MYSQL_ROOT_PASSWORD、MYSQL_PASSWORD、JWT_SECRET（>= 32 字节）
docker compose up -d --build
docker compose ps         # 三个服务都应为 healthy
```

打开 `http://localhost:8088`，用 `admin / 123456` 登录。对外可访问前必须逐个修改默认口令（系统没有首次登录强制改密），并把 `JWT_SECRET` 换成随机值；生成示例：`openssl rand -base64 48`。

常用命令：

```bash
docker compose ps                 # 看三个服务的状态与健康检查
docker compose logs -f backend    # 看后端日志
docker compose logs -f mysql      # 看数据库初始化/连接日志
docker compose down               # 停止并保留数据卷
docker compose down -v            # 停止并清空数据卷；下次 up 会重新导入 docs/04_数据库设计.sql 种子
```

> `down -v` 会同时删除 MySQL 数据卷与封面上传卷，属于破坏性操作；仅用于重置演示环境。已有业务数据时先备份。

## 端口与暴露面

| 服务 | 宿主端口 | 容器端口 | 说明 |
|---|---|---|---|
| frontend | `${WEB_PORT:-8088}` → 80 | 80 | **唯一对外入口**；容器内 Nginx 托管静态资源，并反向代理 `/api/**` 与 `/upload/**` |
| backend | 不映射 | 8080 | 仅容器网络内通过 `backend:8080` 访问；镜像内以非 root（uid 1001）运行 |
| mysql | 不映射 | 3306 | 仅容器网络内通过 `mysql:3306` 访问；`mysql:8.0`，`utf8mb4` 字符集 |

- 只有 frontend 映射宿主端口，因此从宿主无法直接访问 8080 或 3306；调后端看 `docker compose logs -f backend`。
- 前端端口由 `.env` 的 `WEB_PORT` 控制（默认 8088）；改端口后重新 `docker compose up -d` 即可，无需 `--build`。`CORS_ALLOWED_ORIGIN` 默认会按新的 `WEB_PORT` 生成，不用另行修改。
- 容器内 Nginx 已设置 `client_max_body_size 6m`（Excel 导入允许 5MB，留出 multipart 开销）、`proxy_read_timeout 75s`（前端导入导出超时 60s，网关留余量）、SPA history 回退，并将 `/doc.html`、`/v3/api-docs`、`/webjars/`、`/swagger-ui/` 返回 404（见 [frontend/docker/nginx.conf](../../frontend/docker/nginx.conf)）。

### Windows 保留端口

Windows 上（安装 Docker Desktop / WSL2 / Hyper-V 后常见）`8088` 可能落在系统保留端口段，`up` 报错形如：

```text
ports are not available: ... bind: An attempt was made to access a socket in a way forbidden by its access permissions
```

这不是端口被占用。用 `netsh int ipv4 show excludedportrange protocol=tcp` 查看系统排除的端口区间；若 `8088` 落在某个区间内，把 `.env` 的 `WEB_PORT` 改成未保留端口（例如 `9088`；2026-10-25 实测案例），再执行 `docker compose up -d`（无需 `--build`）。访问地址随之变为 `http://localhost:9088`；`CORS_ALLOWED_ORIGIN` 的默认值按 `${WEB_PORT}` 生成，不需要另改。

### healthy 不代表数据库连通

backend 的 healthcheck 只探 `GET /books` 的 HTTP 状态码。后端统一用 HTTP 200 承载业务码，无令牌访问 `/books` 也是 HTTP 200（业务码 401 在响应体里），所以 `healthy` 只说明「进程已能响应 HTTP」，**不说明 MySQL 可用**；`depends_on: service_healthy` 保证的是启动顺序，不是数据库就绪。数据库连不上时，登录等业务请求会报错，可用 `docker compose logs -f backend` 查看连接异常。

## .env 配置

`deploy/docker` 目录下的 `.env` 只用于 compose 的变量替换，`.env.example` 中的值除必填项外都有可用默认值。

| 变量 | 必填 / 默认 | 说明 |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` | **必填**；模板占位 `change-me-root` | MySQL root 口令；缺失或为空时 compose 直接报错 |
| `MYSQL_PASSWORD` | **必填**；模板占位 `change-me-app` | 应用数据库账号（`MYSQL_USER`）的口令；缺失或为空时 compose 直接报错 |
| `JWT_SECRET` | **必填**；模板故意留空 | JWT 签名密钥，长度至少 32 字节；模板留空是为了防止照抄占位值启动，未填时 compose 报错。生成示例：`openssl rand -base64 48` |
| `MYSQL_DATABASE` | `library_db` | **必须保持 `library_db`**：`docs/04_数据库设计.sql` 内硬编码库名，改成其他值会得到空库（后端连上但无表） |
| `MYSQL_USER` | `libms` | 应用数据库账号，MySQL 初始化时创建；backend 以它连接 |
| `WEB_PORT` | `8088` | 前端宿主端口，映射到容器 80 |
| `JWT_EXPIRE` | `86400000`（24 小时） | 令牌有效期（毫秒），必须为正整数；可设 `7200000`（2 小时）作为缩短令牌泄露窗口的最小缓解 |
| `CORS_ALLOWED_ORIGIN` | 注释掉；默认按 `WEB_PORT` 生成 `http://localhost:<端口>,http://127.0.0.1:<端口>` | 浏览器带 `Origin` 的请求会校验。换域名、换 IP 或经其他代理访问时，须显式设为浏览器实际 Origin（逗号分隔），否则登录报 403 `Invalid CORS request`；curl 不带 Origin，测不出来 |
| `APP_TRUST_FORWARDED_HEADER` | `true` | 是否信任 `X-Forwarded-For`；容器 Nginx 用 `$remote_addr` 覆盖该头，无法伪造，所以默认开启。若绕过 Nginx 让后端直接暴露给客户端，改成 `false`，否则审计 IP 可被伪造 |
| `APP_API_DOCS_ENABLED` | `false` | 是否开放接口文档面；默认由 `ApiDocsAccessFilter` 在应用层返回 404。即使改成 `true`，前端 Nginx 仍会对 `/doc.html`、`/v3/api-docs` 等返回 404，仅容器网络内临时调试可用；生产保持 `false` |
| `MAIL_ENABLED` | `false` | 邮件通道开关；关闭时站内通知照常工作 |
| `MAIL_FROM` | `no-reply@libms.local` | 发件人地址 |
| `MAIL_HOST` / `MAIL_PORT` | 空 / `25` | SMTP 服务器与端口；应用未设置时默认 `localhost` / `25`，模板 `MAIL_HOST` 留空，启用邮件时必须填写实际地址 |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | 空 | SMTP 凭据；只放 `.env`，不要提交或外发 |
| `MAIL_SMTP_AUTH` / `MAIL_STARTTLS` | `false` / `false` | 多数服务商需要设为 `true` / `true` |

**哪些变量能传进容器**：compose 的 backend `environment` 只透传列出的变量；下列变量目前**没有**写进 compose，写进 `.env` 也不会进入容器：

- **业务规则**：`LIBMS_RULES_*`（借期、续借、默认可借上限、日罚金、预约保留天数）；
- **限流与定时任务**：`APP_REGISTER_*`（注册限流）、`APP_NOTIFY_*`（提醒天数与 cron）、`APP_NOTIFICATION_EMAIL_SCAN_MS` / `APP_NOTIFICATION_EMAIL_INITIAL_DELAY_MS`、`APP_RESERVATION_EXPIRE_SCAN_MS` / `APP_RESERVATION_EXPIRE_DELAY_MS`；
- **线程与日志**：`SCHEDULING_POOL_SIZE`、`FILE_UPLOAD_DIR`、`LIBMS_LOG_LEVEL`、`MYBATIS_LOG_IMPL`、`MYBATIS_LOG_LEVEL`；
- **邮件重试**：`MAIL_MAX_ATTEMPTS`、`MAIL_BATCH_SIZE`、`MAIL_SKIP_IF_READ`。

需要改这些值时，请在 `docker-compose.yml` 的 `backend.environment` 下补充同名映射，例如：

```yaml
      LIBMS_RULES_BORROW_DAYS: ${LIBMS_RULES_BORROW_DAYS:-30}
```

修改 compose 或 `.env` 后执行 `docker compose up -d` 让 backend 重建生效；规则改法见 [docs/17_定制指南.md](../../docs/17_定制指南.md)，各项默认值见 [deploy/部署说明.md](../部署说明.md) 3.2 节。

**JVM 参数**：当前 `backend/Dockerfile` 与 compose 没有定义 `JAVA_OPTS`，镜像入口固定为 `java -jar /app/app.jar`。需要调堆内存或加 JVM 参数时，可以在自己的 compose override 中覆盖 `entrypoint`，例如：

```yaml
services:
  backend:
    entrypoint: ["java", "-Xms256m", "-Xmx512m", "-jar", "/app/app.jar"]
```

覆盖 `entrypoint` 不会改变镜像里的 `USER libms`、`WORKDIR /app` 与预建的 `/app/logs`、`/app/upload` 目录；也可以自行修改 `backend/Dockerfile` 后重建镜像。

## 服务组成与运行细节

| 服务 | 镜像 / 构建 | 关键配置 |
|---|---|---|
| mysql | `mysql:8.0` | 环境变量：`MYSQL_ROOT_PASSWORD`、`MYSQL_DATABASE`（默认 `library_db`）、`MYSQL_USER`（默认 `libms`）、`MYSQL_PASSWORD`、`TZ=Asia/Shanghai`；启动参数 `--character-set-server=utf8mb4 --collation-server=utf8mb4_general_ci`；挂载命名卷 `mysql-data:/var/lib/mysql`，以及只读挂载 `../../docs/04_数据库设计.sql:/docker-entrypoint-initdb.d/01-init.sql:ro` |
| backend | 本地构建：`backend/Dockerfile`（`maven:3.9-eclipse-temurin-21` 构建 → `eclipse-temurin:21-jre-jammy` 运行） | 复制构建产物 jar 到 `/app/app.jar`；非 root 用户 `libms`（uid 1001）；预建 `/app/logs` 与 `/app/upload` 并归 `libms` 所有；`WORKDIR /app`、`TZ=Asia/Shanghai`、`LOGGING_FILE_PATH=/app/logs`；挂载命名卷 `backend-upload:/app/upload`；依赖 `mysql` 为 `service_healthy` |
| frontend | 本地构建：`frontend/Dockerfile`（`node:22-alpine` 执行 `npm ci` + `npm run build` → `nginx:1.27-alpine`） | 构建时 `ENV VITE_API_BASE=/api`（生产构建默认关闭 Mock 与演示快捷登录）；复制 `frontend/docker/nginx.conf` 与构建产物 `dist`；容器端口 80；依赖 `backend` 为 `service_healthy` |

健康检查与重启策略：

| 服务 | 健康检查 | 间隔 / 超时 / 重试 / 宽限期 | 重启策略 |
|---|---|---|---|
| mysql | `mysqladmin ping -h 127.0.0.1 -uroot -p$$MYSQL_ROOT_PASSWORD --silent`（走 TCP，确认初始化完成后能对外服务） | 10s / 5s / 30 / 300s | `unless-stopped` |
| backend | `curl` 请求 `http://127.0.0.1:8080/books`，HTTP 码为 200 或 401 即通过 | 10s / 5s / 18 / 45s | `unless-stopped` |
| frontend | `wget -q --spider http://127.0.0.1/` | 15s / 5s / 6 / 10s | `unless-stopped` |

- 三个服务都在 compose 中名为 `libms` 的桥接网络中（默认实际 Docker 网络名 `libms_libms`，可用 `docker network ls` 查看）；compose 顶部 `name: libms` 决定默认项目名，默认容器为 `libms-mysql-1`、`libms-backend-1`、`libms-frontend-1`，命名卷为 `libms_mysql-data`、`libms_backend-upload`。如果用 `-p` 或 `COMPOSE_PROJECT_NAME` 改了项目名，用 `docker ps` / `docker volume ls` 查实际名字。
- backend 容器内通过 `DB_HOST=mysql`、`DB_PORT=3306`、`DB_NAME=${MYSQL_DATABASE:-library_db}`、`DB_USERNAME=${MYSQL_USER:-libms}`、`DB_PASSWORD=${MYSQL_PASSWORD}` 连接 MySQL；`JWT_SECRET`、`JWT_EXPIRE`、`CORS_ALLOWED_ORIGIN`、`APP_TRUST_FORWARDED_HEADER`、`APP_API_DOCS_ENABLED` 与 `MAIL_*` 由 compose 从 `.env` 读取后注入容器。
- **首次启动慢**：空卷要先初始化 MySQL 系统表，再执行挂载的 `docs/04_数据库设计.sql`（建库 + 10 表 + 19 CHECK + 种子）；`mysql` 的 `start_period` 设为 300s，期间 `up` 停在 `mysql Waiting` 属正常。后续启动不再重复导入。
- backend 日志同时写控制台与容器内滚动文件 `/app/logs/libms.log`（`docker compose logs -f backend` 看控制台；日志没有单独命名卷，容器重建即丢失，需要长期留存请自行挂卷或采集 stdout）。
- **接口文档面**：compose 默认 `APP_API_DOCS_ENABLED=false`；`ApiDocsAccessFilter` 在应用层返回 404，容器 Nginx 也对文档路径返回 404。Knife4j 5.0.0 的 starter 不再绑定 `knife4j.*`，旧的 `knife4j.enable`、`knife4j.production`、`springdoc.*` 开关已无效。

## 初始化、重置与升级

- MySQL 官方镜像只在**空数据卷**首次启动时执行 `/docker-entrypoint-initdb.d/01-init.sql`，它来自仓库的 `docs/04_数据库设计.sql`：建库、10 张表、索引、19 个 CHECK、种子数据。当前结构基线为 **10 张表 / 19 个 CHECK / 22 个 `idx_*` / 8 个唯一索引（6 个生成列唯一索引）**；初始化后可在容器内按 [deploy/部署说明.md](../部署说明.md) 2.2 的 SQL 核对。
- 回到干净演示态：`docker compose down -v && docker compose up -d`（会清空数据库与上传卷）。只改过 `.env` 想生效，执行 `docker compose up -d`（必要时 `--force-recreate`）。
- 已有数据卷升级结构时，不要在已有数据上重新执行 `docs/04_数据库设计.sql`（会 `DROP TABLE`）；按 [deploy/部署说明.md](../部署说明.md) 2.3 或 [docs/19_升级与迁移.md](../../docs/19_升级与迁移.md) 依次执行 `deploy/sql/` 下的补丁。MySQL 未映射宿主端口，把脚本送进容器执行即可（在 `deploy/docker` 目录下；容器名按实际项目名调整）：

  ```bash
  docker exec -i libms-mysql-1 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 library_db' < ../sql/2026-10-22_check_constraints.sql
  ```

  其他补丁按文件名日期顺序替换脚本路径执行；执行前先备份数据卷或容器内数据库。

- **封面上传目录属主**：镜像已预建 `/app/upload` 并归 `libms`（1001:1001）所有，全新部署的 `backend-upload` 卷会自动继承该属主，无需手工建目录。如果复用早期创建的旧卷且上传报「封面保存失败」，先修正卷属主再启动：

  ```bash
  docker compose run --rm --no-deps --user root --entrypoint sh backend -c "mkdir -p /app/upload && chown -R 1001:1001 /app/upload"
  ```

- **验证记录（2026-10-26）**：生产构建的演示快捷登录按钮为 0；经容器 Nginx 完成「登录 → 上传封面 → 保存 → `/upload/**` 列表显示」全链路，图片真实解码、直链返回 200、控制台 0 错误。早期首次容器化验收（2026-10-22）记录见 [deploy/部署说明.md](../部署说明.md) 6.1 节。

## 备份与恢复

- 容器部署的 MySQL 不暴露宿主端口，`deploy/backup.sh` 默认连接宿主 `localhost:3306`，**不能直接用于容器**。请在宿主机用 `docker exec` 调用 `mysqldump` 导出到宿主目录；完整备份与恢复流程见 [docs/14_运维与故障处置手册.md](../../docs/14_运维与故障处置手册.md) 与 [docs/19_升级与迁移.md](../../docs/19_升级与迁移.md)。
- `backup.sh` 只备份数据库；封面等上传文件在 `backend-upload` 卷（容器内 `/app/upload`），需要单独备份。恢复时数据库与上传目录属于同一套业务数据，应配套恢复。
- `deploy/log_cleanup.sh` 默认连接宿主 MySQL，不适用于容器内的数据库；容器内如需清理 `operation_log`，在容器里执行等价 SQL，或临时映射 MySQL 端口后使用（注意安全）。

## 与本地直跑方式的关系

容器化是另一套部署方式，不替换 `一键启动.bat`、`deploy/start.sh` 或手工 `java -jar` 流程；本地直跑仍按 [docs/从零开始运行手册.md](../../docs/从零开始运行手册.md) 执行。两者共用同一份 `docs/04_数据库设计.sql`，表结构与种子数据一致，但数据库彼此独立：一个是宿主 MySQL 的 `library_db`，另一个在容器数据卷里，互不相通。

容器方案按单实例设计：令牌黑名单、注册限流、登录失败计数、定时任务互斥与统计计数都在 backend 进程内存里，重启清空或从库重建，多实例之间不共享；不要把 backend 扩成多个副本。边界与演进见 [docs/23_架构选择与演进路线.md](../../docs/23_架构选择与演进路线.md)。

## 安全注意

- 口令与 `JWT_SECRET` 只放 `deploy/docker` 目录下的 `.env`（或环境变量），不要提交、不要随包外发；`.env` 不进镜像也不入库。
- 使用模板后务必把 `change-me-root`、`change-me-app` 换掉，并生成随机 `JWT_SECRET`（至少 32 字节）。
- 种子账号（`admin`、`librarian01`、`reader001`–`reader004`）初始口令均为 `123456`，系统没有首次登录强制改密；对外可访问前必须逐个改密。
- 生产构建默认关闭演示账号一键登录（`VITE_DEMO_QUICK_LOGIN=false`），不要手动打开。
- 生产环境请额外配置 HTTPS（在容器 Nginx 之前再加一层带证书的反向代理，或修改配置启用 TLS）；Compose 暴露的宿主端口只提供 HTTP，直接对外会让口令与令牌明文传输。
- **可信代理头**：compose 默认注入 `APP_TRUST_FORWARDED_HEADER=true`，前提是请求经过容器 Nginx——它用 `X-Forwarded-For: $remote_addr` 覆盖该头，客户端无法伪造。若绕过 Nginx 让客户端直连后端（例如自行映射端口），应改为 `false`，否则审计 IP 可被伪造。
- **CORS**：`CORS_ALLOWED_ORIGIN` 的默认值只覆盖 `localhost` 与 `127.0.0.1` 的当前 `WEB_PORT`；通过域名、服务器 IP 或额外代理访问时，必须显式写入浏览器实际 Origin（逗号分隔），否则浏览器登录会被 403 拒绝。
- **接口文档**：保持 `APP_API_DOCS_ENABLED=false`。即使设为 `true`，经前端 Nginx 访问仍会被 404 拦截，只适合容器网络内临时调试。
- **邮件凭据**：`MAIL_*` 中的用户名与密码同样只放 `.env`；邮件通道默认关闭，不配置也能正常使用站内通知。
- **合规**：系统保存读者姓名、手机号、邮箱与借阅记录；任何可被他人访问的部署都应先改默认口令、使用随机密钥并启用 HTTPS。同时按适用法律履行个人信息保护义务，并评估 ICP 备案与网络安全等级保护要求；详见 [SECURITY.md](../../SECURITY.md)。

## 相关文件

- [docker-compose.yml](docker-compose.yml)：三服务编排与健康检查
- [.env.example](.env.example)：环境变量模板
- [deploy/部署说明.md](../部署说明.md)：手工部署、数据库补丁、邮件与定时任务详细说明
- [docs/从零开始运行手册.md](../../docs/从零开始运行手册.md)：本地运行与首次体验
- [docs/04_数据库设计.md](../../docs/04_数据库设计.md) / [docs/04_数据库设计.sql](../../docs/04_数据库设计.sql)：数据库结构与初始化脚本
- [docs/14_运维与故障处置手册.md](../../docs/14_运维与故障处置手册.md)：备份、恢复与故障处置
- [docs/19_升级与迁移.md](../../docs/19_升级与迁移.md)：升级、迁移与回滚
- [docs/23_架构选择与演进路线.md](../../docs/23_架构选择与演进路线.md)：单实例边界与演进
- [SECURITY.md](../../SECURITY.md)：安全策略与部署方责任
- [THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md) / [LICENSE](../../LICENSE)：许可与第三方声明
- [frontend/public/covers/ATTRIBUTION.md](../../frontend/public/covers/ATTRIBUTION.md)：示例封面来源说明

# LibMS 图书借阅管理系统 · 后端

基于 **Spring Boot 3.5.16 + MyBatis-Plus 3.5.5 + MySQL 8.0** 的图书借阅管理系统后端，对应设计文档 `docs/05_设计文档总览.md`。

## 技术栈

| 组件 | 说明 |
|------|------|
| Spring Boot 3.5.16 | 基础框架（JDK 21） |
| MyBatis-Plus 3.5.5 | ORM，免写基础 CRUD + 分页插件 |
| MySQL 8.0 | 数据库（库名 `library_db`） |
| jjwt 0.12.5 | 登录令牌（JWT） |
| Knife4j 5.0.0 | 接口文档（`/doc.html`） |
| Hutool 5.8.27 | 工具库（BCrypt 密码加密等） |
| EasyExcel 4.0.3（POI 5.4.0） | Excel 批量导入与报表导出 |

## 目录结构

```
src/main/java/com/library/
├── annotation/    # 自定义注解（@RequireRole 角色权限）
├── audit/         # 运行时数据一致性巡检（只读执行器 / 规则门面 / SQL 提供者）
│   └── rules/     # 巡检规则族 Provider（借阅 / 罚金 / 软删）与有序注册表
├── common/        # Result / ResultCode / LoginUser / 常量 / 全局异常
├── config/        # 配置（CORS / MyBatis-Plus 分页 / WebMvc / Knife4j）
├── controller/    # 控制层（RESTful）
├── dto/           # 请求参数对象
├── entity/        # 实体（对应 10 张表）
├── event/         # 站内通知业务事件（NotificationEvent）
├── filter/        # 应用层过滤器（接口文档面开关 / 请求 ID / 请求体与上传大小限制）
├── interceptor/   # 登录认证拦截器
├── listener/      # 通知事件监听器（事务提交后落库）
├── mapper/        # MyBatis-Plus Mapper
├── service/       # 服务层（接口 + impl）
├── stats/         # 借阅统计写穿计数器（BorrowStatsProvider / BorrowStatsTracker）
├── task/          # 定时任务（预约过期回收 / 通知提醒 / 邮件投递）
├── utils/         # 工具（JwtUtils / UserContext）
└── vo/            # 响应数据对象
```

## 数据库初始化

1. 确保本机已安装 MySQL 8.0 并启动；
2. 执行建表脚本（含建库、建表、测试数据、索引、核对查询）：

```bash
mysql -u root -p --default-character-set=utf8mb4 < ../docs/04_数据库设计.sql
```

> ⚠️ **Windows 下必须加 `--default-character-set=utf8mb4`**，否则导入中文数据会报 `ERROR 1406: Data too long`。

3. 或使用 Navicat / DataGrip 打开 `docs/04_数据库设计.sql` 整体执行。

## 运行方式

```bash
# 1. 配置数据库连接与 JWT 密钥（均通过环境变量注入，不硬编码）
#    DB_PASSWORD / JWT_SECRET 无默认值、必须显式设置（缺失则启动即失败，fail-fast）
#    Windows(PowerShell):  $env:DB_USERNAME="root"; $env:DB_PASSWORD="你的密码"; $env:JWT_SECRET="随机长密钥(≥32字节)"
#    Linux/Mac:           export DB_USERNAME=root DB_PASSWORD=你的密码 JWT_SECRET=随机长密钥

# 2. 编译打包
mvn clean package -DskipTests

# 3. 启动（默认端口 8080）
mvn spring-boot:run
# 或运行打包产物：
java -jar target/libms-backend-1.0.0.jar
```

## 数据库连接测试方法

1. **启动后看日志**：出现 `Started LibraryApplication` 且无 `Communications link failure` 表示连接成功；
2. **登录接口测试**（curl）：

```bash
curl -X POST http://localhost:8080/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"123456"}'
```

   预期返回 `{"code":200,...,"data":{"token":"...","user":{...}}}`；
3. **接口文档**：默认关闭；需设 `APP_API_DOCS_ENABLED=true` 后访问 `http://localhost:8080/doc.html`，在文档页可直接调试登录接口。

## 测试

```bash
mvn test                                   # 全部 170 项：50 项纯逻辑单测 + 120 项核心服务集成测试
mvn test -Dtest='!*IntegrationTest'        # 只跑 50 项纯逻辑单测（不需要 MySQL）
```

- 集成测试（全部 JUnit 共 25 个测试类 / 170 项 = 50 项纯逻辑 + 120 项集成；集成测试共 17 个测试类 / 120 项，下列为部分示例）：`BorrowServiceIntegrationTest` 18 项 / `ReservationServiceIntegrationTest` 6 项 / `AuthServiceIntegrationTest` 15 项（注册防提权、登录防爆破与锁定、密码指纹改密后旧令牌失效、拦截器 401/403、服务端登出令牌吊销、multipart 登录前 401/超限前 413 守卫）/ `BorrowStatsTrackerIntegrationTest` 21 项（写穿统计计数：借/还/续借/赔偿与 DB 逐项一致、回滚不计数、并发借还与并发对账、外部 SQL 改插删与库重置收敛、空闲重算新语义、同记录 BORROW→RETURN/COMPENSATE 回调重叠 token 级防双计、未初始化 dirty 重建、重建与在途提交竞态防双计/防漏计、按书 held（在借+已赔偿）计数及 BookServiceImpl.update 库存自洽等价性）/ `BorrowStatsCrossDayIntegrationTest` 2 项（注入可变 Clock 验证跨天与 dirty 延迟重建）；纯逻辑另有 `GlobalExceptionHandlerTest` 2 项（业务失败 500 与系统异常 503 分码）等（纯逻辑共 8 个测试类 / 50 项）。用 `@SpringBootTest` 起完整 Spring 上下文，连**独立测试库 `library_db_junit`**（每次测试前用 `../docs/04_数据库设计.sql` 重置表），**不会触碰 `library_db`**。
- 默认连接 `localhost:3306`、`root/123456`；可用 `LIBMS_JUNIT_DB_HOST/PORT/USER/PWD/NAME` 环境变量覆盖（CI 的 MySQL service 即通过环境变量注入）。
- 本机没有 MySQL 时集成测试会以明确的报错信息失败（不会静默跳过）；只跑纯逻辑单测请加 `-Dtest='!*IntegrationTest'`。

## 测试账号

| 账号 | 角色 | 密码 |
|------|------|------|
| admin | 系统管理员 | 123456 |
| librarian01 | 图书管理员 | 123456 |
| reader001 | 读者 | 123456 |

## 接口约定

- 统一响应结构：`{ "code": 200, "msg": "操作成功", "data": {} }`（code=200 成功，401 未登录，403 无权限）
- 认证方式：请求头 `token` 携带 JWT（`jwt.header` 配置）
- 分页返回：`data` 为 `{ records: [], total, size, current }`

> 开发进度：全部 15 个控制器（认证 / 用户 / 图书 / 分类 / 出版社 / 借阅 / 罚金 / 统计 / 公告 / 日志 / 个人中心 / 规则 / 预约 / 巡检 / 通知）均已交付并通过联调测试。

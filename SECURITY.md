# 安全策略（SECURITY）

## 支持范围

- 只维护/修复**最新发布版本**（见 GitHub Releases）；不承诺为旧版本回移安全修复，也不承诺响应时间。
- 本项目是个人开源项目，**不提供公共在线演示、不提供商业支持或 SLA**。

## 报告安全漏洞

- 请通过 GitHub 的 **Security Advisories 私下报告**：仓库页面 → Security → Report a vulnerability（或 `https://github.com/ruisen123/library-management-system/security/advisories/new`）。
- **不要在公开 Issue/PR/讨论里贴漏洞细节或利用代码**。
- 报告请尽量包含：受影响版本/部署方式、复现步骤、影响说明、你的修复建议（如有）。
- 维护者会在方便时查看并决定是否处理；不保证确认/修复时限。

## 默认口令与种子数据（已知、非漏洞）

- `docs/04_数据库设计.sql` 中的演示账号（`admin / 123456` 及其他演示读者/馆员）是**公开的演示口令**，用于本地体验。**任何可被他人访问的部署都必须先改密/停用演示账号**（步骤见 README 的“演示账号”提示与 `docs/14_运维与故障处置手册.md`）。
- `.env`、`JWT_SECRET` 不入库；缺失时启动/Compose 直接 fail-fast。开发期曾使用过一个已轮换作废的本地密钥，**未进入公开仓库**（首个公开提交前已脱敏，现由脚本/环境变量在运行时生成）；请勿复用任何文档示例或历史占位密钥。
- 根目录 `一键启动.bat` 仅用于 Windows 本机演示：未设置 `DB_PASSWORD` 时会回退到演示口令 `123456`，并在首次运行把口令与自动生成的 `JWT_SECRET` 写入本机 `.env.local`（已被 `.gitignore` 排除）；不要把它用于对外部署。
- 若你发现有人把带默认口令的实例暴露在公网：请勿利用，按上条报告/或直接忽略（它不是本项目提供的服务）。

## 已知设计边界（不是漏洞，但你需要知道）

- **单实例**：`TokenBlacklist`（服务端登出吊销）、注册/登录限流、预约过期扫描互斥都在进程内存中；重启会清空黑名单；不支持多实例共享（多实例前需外置到 Redis 或网关，见 docs/23）。
- 令牌有效期由 `JWT_EXPIRE` 控制（默认 24 小时）；改密会使旧令牌失效（密码指纹）；登出吊销仅在当前实例内存有效。生产可缩短 `JWT_EXPIRE` 作为缓解。
- 接口文档面默认关闭（`APP_API_DOCS_ENABLED=false`）；请勿在公网打开 `/doc.html`。
- 容器默认只暴露前端端口（Nginx 反代 `/api/`）；请勿直接映射 3306/8080 到公网；建议前置 HTTPS。
- 上传（封面）落盘在 `/app/upload`（Docker 卷）或 `FILE_UPLOAD_DIR`；备份时别漏；文件类型/大小已有限制但不做杀毒。
- 邮件通道默认关闭；启用需自备 SMTP 凭据。

## 部署方责任（摘要）

1. 改掉所有演示口令；使用强随机 `JWT_SECRET`（≥32 字节）与数据库强口令；`.env` 不外泄。
2. 只暴露必要的端口；使用 HTTPS；限制管理入口的访问来源。
3. 定期备份数据库与上传目录并**演练恢复**（见 docs/14、docs/19）。
4. 关注依赖安全公告：前端锁定依赖在 2026-12-19 复测 `npm audit` 为 0 漏洞；后端已升级至 Spring Boot 3.5.16（Spring Framework 6.2.19、Tomcat 10.1.63、Jackson 2.21.10、Logback 1.5.34、Apache POI 5.4.0、EasyExcel 4.0.3、Knife4j 5.0.0 等），2026-12-19 复测 OSV 公开公告由 95 条降至 3 条；剩余 3 条为 Spring Framework 6.2.19 的问题（Maven Central 的 6.2.x 线无修复版本，开源修复仅见于 Spring Framework 7.0.9 / Spring Boot 4.x）；本项目为纯 REST JSON 应用，不使用 XsltView、SSE 视图片段或启用 HTML 转义的 Errors 错误渲染（参数校验错误仅以 JSON 返回），当前代码路径不适用）。仓库已开启 GitHub Dependabot alerts 与 security updates（请以仓库 Security 页面告警为准）；公开部署请限制暴露面，并自行评估是否升级依赖。你自行升级/引入依赖后请自行复查。
5. 注意个人信息保护：系统保存读者姓名、手机号、邮箱、借阅记录等，部署方是个人信息处理者，应遵守适用的隐私与数据保护要求：告知并取得同意、最小化收集、限定可见范围、设定保存期限、安全保存备份，并提供查阅/更正/删除渠道。
6. 合规义务：在中国境内通过公网提供本系统，部署方需自行评估并完成 ICP 备案、网络安全等级保护等法定义务；面向境外用户时还需评估当地隐私与数据保护法规（如 GDPR 等）。
7. 第三方许可：分发本仓库、构建产物或容器镜像时，请一并附带 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `third-party-licenses/`；若再分发 MySQL/Temurin 等 GPLv2 镜像或镜像 tar，相关 GPL 源码提供义务由分发者自行承担（详见 THIRD_PARTY_NOTICES §4）。
8. 素材版权：示例封面为 CC0/公有领域底图合成的演示图（见 `frontend/public/covers/ATTRIBUTION.md`）；请勿在系统中上传/使用未经授权的出版社封面或网络图片。

## 免责声明

本软件按“现状”提供，不附带任何明示或默示担保；使用本软件产生的风险与后果由部署/使用方自行承担（详见 [LICENSE](LICENSE)）。维护者不对任何数据丢失、泄露、服务中断或第三方索赔负责。

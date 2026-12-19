# LibMS 图书借阅管理系统 · 前端

基于 **Vue3（Composition API + `<script setup>`）+ Vite + Element Plus + Pinia + Vue Router 4 + Axios** 的图书借阅管理系统前端，对应设计文档 `docs/05_设计文档总览.md` 与 `docs/06_UI风格设计文档.md`。接口约定见 `docs/07_前后端联调说明.md`，开发与测试说明见 `docs/18_开发与测试导览.md`。

## 运行方式

环境要求：Node.js **22.13+**（原因见 `docs/18_开发与测试导览.md` 的环境与版本一节）。

```bash
npm ci             # 安装依赖（首次或 package-lock.json 变更后，按锁文件精确安装）
npm run dev        # 启动开发服务器 http://localhost:5173
npm run build      # 生产构建
npm run lint       # ESLint 校验 + 自动修复
npm run lint:check # ESLint 只检查（0 error 0 warning 通过）
npm run test:unit  # Vitest 单元测试（56 项 / 11 文件：dict / download / user store / usePagedList / useCrudPage / useRuleConfig / useBorrowFlow / useReturnFlow / BorrowConfirmBar / ReaderCardAside / ruleWiring）
npm run format     # Prettier 格式化
```

`npm ci` 严格按 `package-lock.json` 安装；需要升级依赖时再改 `package.json` 并运行 `npm install` 更新锁文件。

**Mock 开关**：本地开发默认走真实后端（`.env.development` 中 `VITE_USE_MOCK=false`），请求经 Vite 代理转发至 `http://localhost:8080`。
- 打开 Mock（后端未就绪时可独立演示）：`.env.development` 中改为 `VITE_USE_MOCK=true`

演示账号一键登录由 `VITE_DEMO_QUICK_LOGIN` 控制：开发环境默认开启，生产构建（`.env.production`）默认关闭。

**演示账号**（种子默认账号，密码均为 `123456`，仅本地体验；部署后可能被他人访问时，部署前必须改密或停用）：

| 账号 | 角色 | 默认首页 |
|------|------|----------|
| admin | 系统管理员 | 数据总览 |
| librarian01 | 图书管理员 | 借还办理 |
| reader001 | 读者 | 找书 |

## 目录结构

```
src/
├── api/              # 接口封装（auth/user/book/category/publisher/borrow/fine/stats/notice/log/profile/rule/audit/reservation/notification，共 15 个）
├── components/       # 公共组件（layout/ 布局、AppPager 统一分页条、BookAssistant 图书助理、BookCover 图书封面）
├── composables/      # 公共组合式函数（usePagedList 分页列表 / useCrudPage 标准 CRUD 页 / useRuleConfig 规则配置）
├── router/           # 路由与权限守卫（三角色 + addRoute 动态路由，按钮级权限经模板 v-if）
├── stores/           # Pinia 状态（user.js、notification.js）
├── styles/           # 全局样式（index.css，Element Plus 主色定制）
├── utils/            # 工具（request.js / mock.js / message.js / download.js / dict.js 枚举字典映射）
└── views/            # 页面（admin/ librarian/ reader/ Login.vue Profile.vue；页面私有子组件与逻辑放在各页面同名子目录）
```

## 前端数据模型说明

统一响应结构（后端 Result 约定）：

```json
{ "code": 200, "msg": "操作成功", "data": { } }
```

分页结构：`data` 为 `{ "records": [], "total": 0, "current": 1, "size": 10 }`（`current` 为当前页码，非 `page`）

| 模块 | 方法 | 路径 | 请求参数 | 响应 data |
|------|------|------|----------|-----------|
| 认证 | POST | /auth/login | `{ username, password }` | `{ token, user }` |
| 用户 | GET | /users | `{ page, size, role, keyword, status }` | 分页用户列表 |
| 用户 | POST | /users | 用户对象 | `null` |
| 用户 | PUT | /users/{id} | 用户对象 | `null` |
| 用户 | PUT | /users/{id}/status | — | `null` |
| 用户 | PUT | /users/{id}/password | — | `null` |
| 用户 | DELETE | /users/{id} | — | `null` |
| 图书 | GET | /books | `{ page, size, keyword, categoryId, onlyStock, sort }` | 分页图书 |
| 图书 | GET | /books/{id} | — | 图书详情 |
| 图书 | POST/PUT/DELETE | /books[/{id}] | 图书对象 | `null` |
| 分类 | GET | /categories | — | 分类列表 |
| 分类 | POST/PUT/DELETE | /categories[/{id}] | 分类对象 | `null` |
| 出版社 | GET | /publishers | — | 出版社列表 |
| 出版社 | POST/PUT/DELETE | /publishers[/{id}] | 出版社对象 | `null` |
| 借阅 | GET | /borrow-records | `{ page, size, keyword, status, userId, startDate, endDate }` | 分页借阅记录 |
| 借阅 | GET | /my-borrows | `{ page, size, status, history }` | 分页借阅记录（后端按 Token 强制过滤本人；`history=true` 时仅返回历史借阅、排除在借） |
| 借阅 | GET | /readers | `{ keyword }` | 读者列表（借书办理检索，有关键词 20 / 无关键词 100 条上限） |
| 借阅 | POST | /borrow | `{ userId, bookId }` | 借阅记录 |
| 借阅 | POST | /return | `{ recordId }` | `{ record, overdueDays, fineAmount }` |
| 借阅 | POST | /renew | `{ recordId }` | 借阅记录（应还日期按 libms.rules.renew-days 顺延，默认 30 天） |
| 罚金 | GET | /fines | `{ page, size, status, userId }` | 分页罚金（读者仅本人） |
| 罚金 | PUT | /fines/{id}/pay | — | `null` |
| 罚金 | POST | /fines/compensate | `{ recordId, amount, type, remark }` | `null` |
| 统计 | GET | /stats/overview·trend·pie·top | — | 对应统计数据 |
| 公告 | GET | /notices | `{ page, size, status, onlyPublished }` | 分页公告（读者仅见已发布） |
| 公告 | POST/PUT/DELETE | /notices[/{id}] | 公告对象 | `null` |
| 日志 | GET | /logs | `{ page, size, keyword }` | 分页日志 |
| 个人中心 | GET / PUT | /profile | 资料对象 | 当前用户 / `null` |
| 个人中心 | PUT | /profile/password | `{ oldPassword, newPassword }` | `null` |
| 规则 | GET | /rule/config | — | 借阅规则配置（只读；返回 maxBorrow / borrowDays / renewDays / finePerDay 四项） |

> 完整端点清单（共 **60** 个，含认证 `POST /auth/logout` 退出登录）与角色权限矩阵见 [07_前后端联调说明.md](../docs/07_前后端联调说明.md) §2.1 / §2.3；**本表只是前端调用速查，接口约定与字段以 `docs/07` 和源码为准**。
> 说明：写操作的响应 `data` 取决于端点——多数增删改端点返回 `Result<Void>`（`data` 为 `null`）；借书/还书/续借、登录/注册、封面上传/导入、预约/取消预约、通知全部已读/扫描、巡检等返回对应数据对象（或字符串、数字）。前端按 `code`/`msg` 判断成败，具体以本表、`docs/07` 和源码为准。

> 页面组件共 **17** 个：登录 / 数据总览 / 用户管理 / 图书档案管理 / 分类管理 / 出版社管理 / 公告 / 罚金管理 / 借还办理 / 借阅记录查询 / 借阅规则 / 操作日志 / 找书 / 图书详情 / 我的书架 / 消息中心 / 个人中心。其中 `BookDetail.vue`（图书详情）是唯一隐藏路由页（不显示在侧边菜单）；`NotificationCenter.vue`（消息中心）在读者侧边栏与顶栏铃铛都有入口；`Profile.vue`（个人中心）为三个角色共用。

## 改动目的

## 影响面

- 接口 / 表结构 / 前端页面 / 配置：
- 行为是否变化（若变化，迁移/文档同步说明）：

## 测试

- [ ] 前端：`npm run lint:check` 0 error 0 warning；`npm run test:unit` 通过；`npm run build` 通过
- [ ] 后端：`mvn -B test` 全部通过
- [ ] 全量回归（若涉及接口/业务/前端）：20 套件 612 项 + 专项 4/4 65 项、0 SKIP（命令见 docs/18）
- [ ] 结构变动已同步 `test/ci_structure_check.py` 期望值（若新增/删除接口、页面、表）

## 文档与约定

- [ ] 改了规则 → 已按 docs/17 同步全部入口/测试/文档
- [ ] 改了扩展点/新模块/页面 → 已更新 docs/16、docs/21（或 docs/20 走查）、docs/README
- [ ] 写操作有 `@RequireRole` + `operationLogService.record` + 时间/逻辑删除字段重置
- [ ] 没有提交 `.env`、密钥、真实个人数据、运行时生成物（test/artifacts 报告等）

## 备注（给维护者）

> 提醒：维护者不承诺响应时间；见 README 维护声明与 CONTRIBUTING.md。

# Lumen · 高考真题 AI 学习工作台管理端

面向运营与系统管理员的后台界面，负责用户与权限、题库资源、模型配置及全站学情统计。

- 后端服务：https://github.com/lny178/exam-ai-workbench
- 用户端：https://github.com/lny178/exam-ai-web

## 功能

- **系统管理**：用户、角色、菜单、部门、租户与字典维护，RBAC 与数据权限配置
- **学情汇总**：按用户、科目、年份、日期维度汇总正确率、得分与作答量，识别整体薄弱科目
- **题库与资源**：真题 Markdown、Policy 政策数据与试卷解析的研究与维护入口
- **模型与知识库**：大模型接入参数、知识库与文档切分配置，密钥由后端环境变量注入
- **工作流编排**：AI 流程与审批流定义、节点配置与发布
- **站内通知**：SSE 长连接接收后端任务与系统消息

## 技术栈

| 层 | 选型 |
| --- | --- |
| 框架 | Vben Admin 5（pnpm + Turbo Monorepo）、Vue 3、TypeScript |
| UI | Ant Design Vue、UnoCSS |
| 构建 | Vite |
| 服务对接 | `/api` 反向代理，运行时 `UPSTREAM_HOST` 指向后端 |

## 本地开发

需要 Node.js 与 pnpm。

```bash
pnpm install
pnpm dev
```

开发服务器默认监听 `5666`，接口通过 `/api` 代理到后端 `6039`；Docker 部署时由 `apps/web-antd/.env` 中的 `UPSTREAM_HOST` 指定后端地址。

```bash
pnpm build:antd
```

## 服务端口

| 服务 | 端口 |
| --- | --- |
| 管理端 | 5666 |
| 用户端 | 5137 |
| 后端 API | 6039 |

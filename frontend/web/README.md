# Lumen · 高考真题 AI 学习工作台用户端

面向高考真题练习的学习端界面，与后端服务配合提供智能组卷、答题判分、错题归档与流式答疑。

- 后端服务：https://github.com/lny178/exam-ai-workbench
- 管理端：https://github.com/lny178/exam-ai-admin

## 功能

- **智能组卷出题**：按年份、科目、题型、题量配置条件，生成真题试卷并逐题展示原卷解析
- **真题练习**：整卷与单题两种模式，答题卡实时显示进度，交卷前校验漏答并定位到具体题目
- **拍照判题**：上传试卷照片或 PDF 页面，提交后端 OCR 识别与题库原文判分，展示判分明细
- **错题本**：交卷后自动归档错题，按科目与知识点分组，支持重做并跳回原题
- **AI 答疑**：题目旁直接追问，SSE 流式输出，对话上下文由后端按会话保存在 Redis
- **学情评测报告**：按正确率、得分与作答量展示个人学情，标注薄弱科目
- **高考政策检索**：对接官网政策采集结果，回答报名、志愿、录取类问题

## 技术栈

| 层 | 选型 |
| --- | --- |
| 框架 | Vue 3、TypeScript、Vite |
| UI | Element Plus、UnoCSS |
| 状态与路由 | Pinia、pinia-plugin-persistedstate、Vue Router |
| 请求与图表 | hook-fetch、ECharts |
| 工程化 | pnpm、ESLint、Stylelint、Vue-TSC |

## 本地开发

需要 Node.js 22.13.0 及以上、pnpm 11.0.9。

```bash
npm install --global pnpm@11.0.9
pnpm install --frozen-lockfile
pnpm dev
```

开发服务器默认通过 Vite 同源代理转发 `/dev-api` 到后端 `6039` 端口；生产环境由 Nginx 将 `/prod-api` 转发到后端。接口地址与客户端标识在 `.env.development`、`.env.production` 中配置。

```bash
pnpm build
pnpm preview
```

## 服务端口

| 服务 | 端口 |
| --- | --- |
| 用户端 | 5137 |
| 管理端 | 5666 |
| 后端 API | 6039 |

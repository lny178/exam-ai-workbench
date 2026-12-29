# Lumen · 高考真题 AI 学习工作台

![Backend CI](https://github.com/lny178/exam-ai-workbench/actions/workflows/backend-test.yml/badge.svg)

面向高考真题场景的 AI 学习工作台：**智能组卷出题、拍照判题、AI 答疑、学情评测报告与官网政策检索**一站式打通。后端基于 Java 21 / Spring Boot 3.5 构建，以 LangChain4j + RAG 混合检索驱动问答，配合 Python 独立进程承担 OCR 与政策采集，前端用户端与管理端分离部署。

---

## 界面预览

**1. 高考真题 AI 助手首页** —— 智能测评、智能出题入口与学习引导

![高考真题 AI 助手首页](docs/screenshots/01-home.png)

**2. 智能测评组卷** —— 近十年北京高考真题答题卡与交卷校验

![智能测评组卷](docs/screenshots/02-exam-assessment.png)

**3. 智能出题条件配置** —— 按学科、年份、题量组合抽题

![智能出题条件配置](docs/screenshots/03-quiz-config.png)

**4. AI 逐题解析** —— 依据原卷答案区生成解析，可回看原卷 PDF

![AI 逐题解析](docs/screenshots/04-ai-explanation.png)

**5. 拍题判分入口** —— 上传作答照片/PDF，校对年份、科目、题号等识别字段后发起 AI 判分

![拍题判分入口](docs/screenshots/05-ocr-grading.png)

**6. 错题本与分科统计** —— 汇总错题总数、待复习数与学科分布，支持「问 AI 讲解」与按状态筛选

![错题本与分科统计](docs/screenshots/06-wrongbook.png)

**7. 错题掌握状态管理** —— 「已掌握」筛选，记录错误次数与正确答案，支持标记未掌握或移除

![错题掌握状态管理](docs/screenshots/07-wrongbook-mastered.png)

**8. 判分结果与学情报告** —— AI 试题分析与逐题解析、累计得分统计与失分分布

![判分结果与学情报告](docs/screenshots/08-ocr-analysis-report.png)

**9. 单题精讲与原题回看** —— 按年份、科目、题号定位真题，查看题库解析、标准答案与原卷 PDF

![单题精讲与原题回看](docs/screenshots/09-single-question-explanation.png)

---

## 系统架构与数据流

```mermaid
flowchart LR
    UI["用户端 / 管理端<br/>Vue 3 + Vite"] --> SEC["Sa-Token 鉴权与限流"]
    SEC --> EXAM["lumen-exam 业务层"]

    EXAM --> RAG["LangChain4j RAG<br/>关键词 + 语义混合检索"]
    RAG --> BANK["2017-2026 北京卷<br/>82 份真题 Markdown"]
    RAG --> LLM["大模型 API<br/>密钥走环境变量"]
    EXAM --> SSE["SSE 流式输出"] --> UI

    EXAM --> REDIS[("Redis<br/>会话记忆")]
    EXAM --> MYSQL[("MySQL<br/>判分记录 / 错题本 / 学情")]
    EXAM -->|"HTTP + 超时降级"| OCR["Python OCR 旁路<br/>识别与结构化抽取"]
    EXAM -->|"HTTP + 3s 超时降级"| POLICY["Python 采集旁路<br/>官网政策通知"]
```

**可核实规模**：2017–2026 北京卷真题 Markdown 82 份（约 3.0 MB）、134 个测试类（其中 116 个带 `dev` 标签纳入单元测试分组）、6 个业务模块。

---

## 技术亮点

| 亮点 | 实现要点 |
| --- | --- |
| **RAG 抗幻觉** | 关键词 + 语义混合检索定位真题，解析优先取自原卷答案区；题库与官网政策均无依据时主动拒答，不编题、不编造解析 |
| **确定性结构化** | 拍照场景由本地 Python OCR 完成文字识别，年份/科目/题号/手写答案用 Java 正则确定性抽取，判分一律回题库原文校对，不依赖 OCR 还原度 |
| **流式交互与资源收尾** | SSE 流式返回回答与逐题解析，监听连接状态，断连立即中断上游生成并释放线程与连接 |
| **服务无状态** | 对话记忆按会话 ID 存 Redis，服务端无状态，支持多实例水平扩展，无需粘性会话 |
| **旁路服务降级** | OCR、政策采集为独立 Python 进程，Java 侧设置超时与降级保护；任一服务不可用时退回主链路，不影响真题问答 |
| **安全与治理** | Sa-Token 多租户鉴权 + 按用户维度限流拦截器；模型与第三方密钥全部外置为环境变量，配置文件无明文凭据 |

---

## 功能

**智能出题（组卷）**

- 按年份、科目、题型等条件从 2017–2026 北京高考真题库智能抽题组卷，支持自定义题量
- 逐题解析直接取自原卷答案区，经过题号、选项、水印、页脚噪声清洗后结构化输出，杜绝模型编造答案
- 输出格式与答题卡片组件直接对齐，组卷结果可立即进入练习与判分流程

**拍照判题（OCR 识别）**

- 上传试卷照片或 PDF 页面，本地 Python OCR 识别文字，正则抽取年份、科目、题号及手写答案
- 以识别结果定位到题库原题，用原卷标准答案判分；OCR 识别失败或服务不可用时自动降级至多模态模型链路
- 支持整页作答识别与逐题定位，兼顾数学符号易丢失的 OCR 短板
- 判分完成后生成 AI 试题分析与逐题新解析，展示累计得分与失分分布

**智能评测报告**

- 判分结果实时落库，按「用户 / 科目 / 年份 / 日期」四个维度聚合正确率、得分与作答量
- 自动识别薄弱科目（设置最小样本量阈值，避免少量题目的偶然波动误导结论）
- 用户端查看个人学情，管理端查看全站汇总，共用同一套统计口径

**AI 对话答疑**

- 在题目旁直接追问，SSE 流式返回，首字延迟可控
- 对话上下文按会话保存在 Redis，跨设备、跨实例接续
- 命中真题解析时优先引用题库内容；问题涉及报名、志愿、录取等政策时优先引用官网通知原文，无依据则如实说明并拒答

**高考政策信息检索**

- Java 侧政策检索客户端对接 Python 采集服务，后者定时抓取北京教育考试院、北京市教委等官网通知入库
- 按问句做全文检索，将官方原文作为上下文注入回答，补齐「真题库只收试卷」带来的政策问答缺口
- 采集服务不可用时 3 秒超时降级，退回原有问答流程

**真题练习与错题本**

- 按年份、科目、题型筛选历年真题，支持整卷练习与单题练习；答题卡实时显示进度，交卷前校验漏答并逐题定位
- 题干支持图片，图文混排按原卷版式渲染
- 交卷后自动归档错题，按科目/知识点分组，记录作答次数与最近一次错误答案，支持「重新做一遍」并跳转回原题
- 错题本提供「全部 / 待复习 / 已掌握」筛选与分科统计，可标记掌握状态、移除条目或直接发起「问 AI 讲解」
- 单题精讲按年份、科目、题号定位真题，展示题库解析、标准答案与原卷 PDF 回看入口

**平台能力**

- 多租户、RBAC 权限、菜单与数据权限
- 模型接入、知识库、工作流编排
- Spring Boot Admin 监控实例健康与日志；JUnit 5 + JaCoCo 单元测试与覆盖率，GitHub Actions 自动执行

---

## 技术栈

| 层 | 选型 |
| --- | --- |
| 运行时 | Java 21、Spring Boot 3.5、Undertow |
| 持久层 | MySQL 8、MyBatis-Plus 3.5、JdbcTemplate（题库动态查询） |
| 缓存/会话 | Redis 5、Redisson |
| 鉴权 | Sa-Token（多端登录、租户隔离） |
| AI | LangChain4j、LangGraph4j、RAG 混合检索、SSE 流式输出 |
| 旁路服务 | Python 独立进程（OCR 识别、官网政策采集），HTTP 对接 + 超时降级 |
| 前端 | Vue 3、Vite、TypeScript、Element Plus、UnoCSS |
| 管理端 | Vben Admin 5（Vue 3 + Ant Design Vue） |
| 监控与 CI | Spring Boot Admin、Actuator、GitHub Actions |

---

## 模块划分

```
lumen-ai-main
├── lumen-admin                 启动模块，聚合所有业务模块
├── lumen-common                基础设施
│   ├── lumen-common-core       通用工具、异常、统一响应
│   ├── lumen-common-web        Web 配置、全局异常、参数校验
│   ├── lumen-common-security   鉴权注解与拦截
│   ├── lumen-common-mybatis    分页、多租户 SQL 注入
│   ├── lumen-common-redis      缓存与分布式锁
│   ├── lumen-common-sse        流式响应
│   └── ...                     日志、excel、oss、sms 等
├── lumen-modules
│   ├── lumen-system            用户、角色、菜单、租户、字典
│   ├── lumen-chat              对话、模型接入、知识库、多模态 OCR
│   ├── lumen-exam              高考真题业务
│   │   ├── chat                智能组卷、AI 答疑、流式输出
│   │   ├── ocr                 拍照识别与结构化抽取
│   │   ├── analysis            答题数据与评测报告
│   │   ├── ai/rag              真题混合检索、试卷解析与切分
│   │   ├── crawler             官网政策检索客户端
│   │   ├── wrongbook           错题本
│   │   └── web                 访问限流与客户端标识
│   ├── lumen-aiflow            AI 工作流编排
│   └── lumen-workflow          审批流
└── lumen-extend
    ├── lumen-monitor-admin     监控台
    └── lumen-snailjob-server   分布式任务调度
```

---

## 快速开始

**环境**

- JDK 21
- MySQL 8.0
- Redis 5+
- Node.js 22+、pnpm

**1. 建库**

```bash
mysql -uroot -p -e "CREATE DATABASE \`lumen\` DEFAULT CHARSET utf8mb4;"
mysql -uroot -p lumen < docs/script/sql/lumen-ai.sql
```

**2. 改配置**

`lumen-admin/src/main/resources/application-dev.yml` 里改数据库与 Redis 连接；AI 相关密钥统一走环境变量，不要写进配置文件：

```bash
set EXAM_CHAT_BASE_URL=https://your-llm-endpoint
set EXAM_CHAT_MODEL=your-model-name
```

拍照 OCR 与官网政策检索默认连接本机 Python 旁路服务（`127.0.0.1:8001` 等），可在 `application-local.yml` 中覆盖地址；未启动旁路服务时主链路自动降级。

**3. 起服务端**

```bash
mvn clean package -DskipTests
java -jar lumen-admin/target/lumen-admin.jar --spring.profiles.active=dev
```

启动后监听 `6039`，健康检查 `/actuator/health`。

**4. 前端工程**

- 用户端（Vue 3 + Vite + TypeScript）：https://github.com/lny178/exam-ai-web
- 管理端（Vben Admin 5）：https://github.com/lny178/exam-ai-admin

本仓库仅包含后端服务与题库资源，需分别启动前端工程后对接上述后端端口。

默认账号 `admin / admin123`，租户 `000000`（仅用于本地演示，部署时请修改）。

**本地复现边界**（本仓库不含以下组件，运行完整链路需自备）：

- **前端工程**：用户端与管理端为独立仓库，需分别启动后对接后端 `6039` 端口。
- **Python 旁路服务**：OCR 识别与官网政策采集为独立进程，默认连接 `127.0.0.1:8001` 等本机地址；未启动时主链路自动降级，不影响真题问答与组卷。
- **真题数据导入**：`docs/script/sql/lumen-ai.sql` 为表结构脚本，真题内容来自 `lumen-modules/lumen-exam/src/main/resources/docs/` 下的 82 份 Markdown，需通过项目内导入流程写入题库表后使用。
- **模型与第三方密钥**：统一通过环境变量注入，配置文件不含明文凭据；未配置大模型时仅可运行不依赖外部模型的单元测试。

---

## 关键设计取舍

**1. 对话记忆放 Redis，且不设过期**

学习场景里用户经常隔几天回来接着问，本地缓存一重启就丢、多实例部署又对不上。放 Redis 后服务端完全无状态，扩容不用考虑粘性会话。代价是内存持续增长，所以按会话 ID 分 key、按最近活跃时间做冷数据清理，而不是给每条对话设 TTL。

**2. 题库走 JdbcTemplate，错题本走 MyBatis**

题库表是外部导入的，字段随年份和科目变化，很多查询是动态拼出来的，用 JdbcTemplate 比维护一堆 XML 更清楚。错题本是自研业务表，结构稳定、需要分页与字段映射，用 MyBatis 更省事。两套并存不是妥协，是按数据形态分工。

**3. 拍照判题不让 OCR 承担判分职责**

OCR 对数学符号（如集合交集、负号）存在固有识别误差，若直接拿 OCR 文本当题干和答案，判分结果不可靠。因此把 OCR 仅用于「定位试卷与题号」，结构化字段由正则确定性提取，标准答案一律回题库原文读取；识别失败再降级到多模态模型，兼顾准确率与成本。

**4. 以「有据可依」约束模型输出**

无论是智能组卷、逐题解析还是政策问答，都遵循「先检索、再生成」：组卷解析取原卷答案区，政策问答引用官网通知原文，两者均无命中时宁可拒答也不让模型自由发挥。代价是覆盖不到的题目会显式返回「未收录」，换来的是学习场景下更重要的可信度。

**5. SSE 断连必须立刻收尾**

浏览器关页面时不会通知服务端，如果只在正常流程里释放上游流，线程和连接会一直挂着。所以在发送端监听连接状态，一旦写失败立即中断下游生成并释放资源，避免慢请求堆积拖垮线程池。

**6. 限流放在拦截器而不是网关**

当前部署形态是单服务，限流规则又依赖登录态（按用户维度计数），放拦截器能直接拿到 Sa-Token 的会话信息，少一次远程调用。如果后面拆网关，这层规则可以原样搬过去。

---

## 目录约定

- 后端接口统一 `/{模块}/{资源}` 前缀，响应体固定 `{ code, msg, data }`
- 前端请求封装在 `src/api`，页面不直接调 axios
- 颜色、圆角、阴影只在 `src/styles/tokens.scss` 定义，组件里不写死色值

---


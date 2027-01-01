# Lumen · 高考真题 AI 学习工作台

![Backend CI](https://github.com/lny178/exam-ai-workbench/actions/workflows/backend-test.yml/badge.svg)

面向北京高考真题的 AI 学习与评测系统：按条件组卷出题、拍照判题、错题归档、学情评测、AI 答疑与官网政策检索。单仓库包含后端服务、用户端与管理端；后端基于 Java 21 / Spring Boot 3.5，以 LangChain4j + RAG 混合检索驱动问答，Python 独立进程承担 OCR 识别与政策采集。

## 项目概览

| 维度 | 内容 |
| --- | --- |
| 题库范围 | 2017–2026 年北京卷真题 Markdown 82 份（约 3.0 MB），含原卷答案区与解析 |
| 学习链路 | 组卷出题 → 答题/拍照判题 → 错题归档 → 学情报告 → 单题精讲与追问 |
| 核心能力 | 智能组卷、拍照判题（OCR）、智能评测报告、AI 答疑、政策检索、真题练习与错题本 |
| 工程规模 | 6 个业务模块，134 个测试类（116 个纳入 `dev` 单元测试分组），JUnit 5 + JaCoCo |
| 交付形态 | 后端 `lumen-admin`、用户端 `frontend/web`、管理端 `frontend/admin`，Python 旁路独立部署 |

**能力入口一览**

| 能力 | 主要接口 | 依赖 | 输出 |
| --- | --- | --- | --- |
| 智能组卷 | `GET /exam/quiz/generate`、`/exam/quiz/options` | 真题库、检索器 | 按年份/科目/题型抽取的题目与逐题解析 |
| AI 单题精讲 | `POST /exam/quiz/explain`、`GET /exam/papers/{year}/{subject}` | 真题库、大模型 | 原卷答案区解析、标准答案、原卷 PDF 入口 |
| AI 对话答疑 | `GET /exam/chat`（SSE） | Redis 会话、混合检索、大模型、政策库 | 流式回答，引用题库或官网原文 |
| 拍照判题 | `POST /exam/page/solve`、`/exam/page/ocr`、`/exam/pdf/page` | Python OCR 旁路、题库原文 | 判分结果、逐题解析、学情数据 |
| 评测报告 | `POST /exam/analysis` | MySQL 判分与作答记录 | 按用户/科目/年份/日期聚合的得分与薄弱科目 |
| 真题练习与错题本 | `GET /exam/wrong-book` | MySQL、题库 | 错题列表、掌握状态、分科统计、重做入口 |
| 知识库维护 | `POST /exam/knowledge/import`、`/exam/knowledge/reload` | 题库 Markdown | 题库导入与索引重载 |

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

## 系统架构

### 分层结构

```mermaid
flowchart TB
    subgraph FE["表现层"]
        WEB["用户端<br/>frontend/web · Vue 3 + Vite + TS"]
        ADMIN["管理端<br/>frontend/admin · Vben Admin 5"]
    end

    subgraph GW["接入与治理层"]
        AUTH["Sa-Token 鉴权<br/>多租户 / RBAC / 数据权限"]
        LIMIT["限流拦截器<br/>按 IP 两级配额 · Redis 计数"]
        SSE["SSE 流式输出<br/>SseEmitter"]
    end

    subgraph BIZ["业务应用层"]
        EXAM["lumen-exam<br/>组卷 · 判题 · 评测 · 错题本 · 答疑"]
        PLATFORM["平台模块<br/>lumen-system / chat / aiflow / workflow"]
    end

    subgraph AI["AI 与检索层"]
        RETRIEVE["RAG 混合检索<br/>关键词 + 语义 · 年份/科目元数据过滤"]
        LLM["大模型 API<br/>LangChain4j · 密钥走环境变量"]
    end

    subgraph DATA["数据层"]
        REDIS[("Redis<br/>会话上下文 / 限流计数 / 分布式锁")]
        MYSQL[("MySQL 8<br/>题库 / 判分记录 / 错题本 / 学情")]
        DOCS[("题库文档<br/>82 份真题 Markdown + 原卷 PDF")]
        POLICYDB[("政策库<br/>官网通知全文")]
    end

    subgraph SIDE["Python 旁路（独立进程）"]
        OCR["OCR 服务<br/>试卷识别与字段抽取"]
        CRAWLER["采集服务<br/>考试院 / 教委官网通知"]
    end

    WEB --> AUTH
    ADMIN --> AUTH
    AUTH --> LIMIT
    LIMIT --> EXAM
    LIMIT --> PLATFORM
    EXAM --> SSE
    SSE --> WEB
    EXAM --> RETRIEVE
    PLATFORM --> RETRIEVE
    RETRIEVE --> DOCS
    RETRIEVE --> POLICYDB
    RETRIEVE --> LLM
    EXAM --> REDIS
    EXAM --> MYSQL
    EXAM -->|"HTTP + 超时降级"| OCR
    EXAM -->|"HTTP + 3s 超时降级"| CRAWLER
    CRAWLER --> POLICYDB
```

### 三条核心链路

**1. 智能组卷与单题精讲**

```mermaid
flowchart LR
    A["用户选择年份 / 科目 / 题型 / 题量"] --> B["GET /exam/quiz/generate"]
    B --> C["JdbcTemplate 查询题库表"]
    C --> D["按原卷答案区提取解析<br/>清洗题号 / 选项 / 水印 / 页脚"]
    D --> E["结构化题目与解析<br/>对齐答题卡片输出"]
    E --> F["练习交卷 → 错题归档"]
```

**2. 拍照判题与学情报告**

```mermaid
flowchart LR
    A["上传作答照片 / PDF"] --> B["Python OCR 识别"]
    B --> C["Java 正则抽取<br/>年份 / 科目 / 题号 / 手写答案"]
    C --> D["回题库原文校对标准答案"]
    D --> E["OCR 失败 → 降级多模态链路"]
    D --> F["判分结果落 MySQL"]
    F --> G["/exam/analysis 聚合<br/>得分 / 失分分布 / 薄弱科目"]
    F --> H["错题自动归档"]
```

**3. 政策问答（先检索、再生成）**

```mermaid
flowchart LR
    A["用户提问"] --> B["关键词 + 语义混合检索"]
    B --> C{"命中真题或官网原文?"}
    C -->|"是"| D["引用原文注入上下文"]
    C -->|"否"| E["返回「未收录」或拒答"]
    D --> F["SSE 流式返回回答"]
    F --> G["最近 12 条上下文存 Redis"]
```

### 模块职责与代码入口

| 层 / 模块 | 职责 | 关键入口 |
| --- | --- | --- |
| `lumen-admin` | 启动模块，聚合业务模块，监听 `6039` | `LumenAdminApplication` |
| `lumen-common-*` | 统一响应、全局异常、鉴权注解、多租户 SQL 注入、缓存与分布式锁、SSE 封装 | `lumen-common-core` / `web` / `security` / `mybatis` / `redis` / `sse` |
| `lumen-system` | 用户、角色、菜单、租户、字典 | RBAC 与数据权限相关服务 |
| `lumen-chat` | 对话、模型接入、知识库、多模态 OCR | 模型适配器与知识检索服务 |
| `lumen-exam/chat` | 智能组卷、AI 答疑、流式输出 | `ExamQuizService`、`ExamChatController`、`ExamChatMemory` |
| `lumen-exam/ai/rag` | 年份/科目元数据过滤、中文关键词与语义混合检索、试卷解析切分 | `BeijingExamKeywordContentRetriever`、`BeijingExamHybridContentRetriever` |
| `lumen-exam/ocr` | 拍照识别与结构化抽取 | `ExamPageOcrService`、`ExamPageController` |
| `lumen-exam/analysis` | 判分记录与学情统计 | `ExamAnalysisService`、`ExamAnalysisController` |
| `lumen-exam/wrongbook` | 错题归档、掌握状态与分科统计 | `ExamWrongBookController` |
| `lumen-exam/crawler` | 官网政策检索客户端 | `CrawlerClient`（3s 超时降级） |
| `lumen-exam/web` | 访问限流与客户端标识 | `ExamRateLimitInterceptor` |
| `lumen-aiflow` / `lumen-workflow` | AI 工作流编排、审批流 | 流程定义与执行服务 |
| `lumen-extend` | 监控台、分布式任务调度 | `lumen-monitor-admin`、`lumen-snailjob-server` |
| `frontend/web` | 用户端：首页、组卷、练习、拍题判分、错题本、学情 | `frontend/web/src` |
| `frontend/admin` | 管理端：系统管理、题库与学情统计、模型与知识库配置 | `frontend/admin/apps/web-antd/src` |

### 部署形态

| 组件 | 默认地址 / 端口 | 说明 |
| --- | --- | --- |
| 后端服务 | `http://localhost:6039` | 健康检查 `/actuator/health` |
| 用户端 | `http://localhost:5173` | Vite 开发服务，对接后端 `6039` |
| 管理端 | `http://localhost:5666` | Vben Admin 5 开发服务（`VITE_PORT=5666`），对接后端 `6039` |
| MySQL / Redis | 按 `application-dev.yml` 配置 | 默认本地实例 |
| Python OCR / 采集旁路 | `127.0.0.1:8001` 等 | 独立进程；不可用时 HTTP 超时降级，主链路不受影响 |

---

## 技术亮点

| 能力 | 实现 | 边界与取舍 |
| --- | --- | --- |
| **RAG 抗幻觉** | 关键词 + 语义混合检索定位真题，解析优先取自原卷答案区；政策问答引用官网原文 | 无依据时返回「未收录」或拒答，以覆盖度换可信度 |
| **拍照判题** | Python OCR 定位试卷与题号，Java 正则抽取结构化字段，判分回题库原文校对；失败降级多模态 | OCR 不直接判分，规避数学符号识别误差 |
| **SSE 流式输出** | `SseEmitter` 超时与上游重试预算对齐，`send()` 失败即 `complete()` | 不调用 `completeWithError`，避免响应已转 `text/event-stream` 后触发无效异常日志 |
| **会话上下文** | 最近 12 条上下文按「访问者标识 + 会话 ID」存 Redis，空闲过期可配，1 万会话上限兜底；Redis 异常降级本地 Caffeine | 只缓存上下文，聊天记录由 `chat_message` 表持久化；降级期间重启会丢上下文 |
| **Python 旁路** | OCR 与政策采集为独立进程，HTTP 对接 + 超时降级 | 任一旁路不可用不影响真题问答与组卷 |
| **鉴权与限流** | Sa-Token 多租户鉴权；免登录 `/exam/**` 由拦截器按 IP 做两级配额（chat 6 次/分、其余 30 次/分），计数落 Redis，超限返回 429 | 同一出口 IP 共享配额；Redis 不可用时降级本地计数 |
| **持久层分工** | 题库动态条件查询用 JdbcTemplate，错题本与判分记录用 MyBatis-Plus | 两套 SQL 风格并存，按查询形态分工 |

工程实现的细节与取舍见源码注释：`ExamChatMemory`、`ExamRateLimitInterceptor`、`ExamChatController`。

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
- 对话上下文按「访问者标识 + 会话 ID」存 Redis，后端重启与多实例部署均可接续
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
exam-ai-workbench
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
├── lumen-extend
│   ├── lumen-monitor-admin     监控台
│   └── lumen-snailjob-server   分布式任务调度
└── frontend                    前端工程
    ├── web                     用户端：Vue 3 + Vite + TypeScript
    └── admin                   管理端：Vben Admin 5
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

前端位于本仓库 `frontend/` 下，两端独立安装与启动，默认对接后端 `6039` 端口：

```bash
cd frontend/web && pnpm install && pnpm dev
cd frontend/admin && pnpm install && pnpm dev:antd
```

默认账号 `admin / admin123`，租户 `000000`（仅用于本地演示，部署时请修改）。

**本地复现边界**（本仓库不含以下组件，运行完整链路需自备）：
- **Python 旁路服务**：OCR 识别与官网政策采集为独立进程，默认连接 `127.0.0.1:8001` 等本机地址；未启动时主链路自动降级，不影响真题问答与组卷。
- **真题数据导入**：`docs/script/sql/lumen-ai.sql` 为表结构脚本，真题内容来自 `lumen-modules/lumen-exam/src/main/resources/docs/` 下的 82 份 Markdown，需通过项目内导入流程写入题库表后使用。
- **模型与第三方密钥**：统一通过环境变量注入，配置文件不含明文凭据；未配置大模型时仅可运行不依赖外部模型的单元测试。

---

## 目录约定

- 后端接口统一 `/{模块}/{资源}` 前缀，响应体固定 `{ code, msg, data }`
- 前端请求封装在 `src/api`，页面不直接调 axios
- 颜色、圆角、阴影只在 `src/styles/tokens.scss` 定义，组件里不写死色值

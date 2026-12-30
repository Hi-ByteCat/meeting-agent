# Meeting Agent · AI 会议助手

**可私有化本地部署的 AI 会议知识库与可控执行助理**

`Java 21` · `Spring Boot 3.5` · `Spring AI` · `MySQL 8` · `Redis 7` · `Elasticsearch 8` · `FunASR (Paraformer + CAM++)` · `BGE` · `Vue 3` · `TypeScript`

上传会议录音或录屏，本地完成**语音转文字、说话人区分、声纹认人、错字修正、结构化纪要与待办提取**；支持**双栏纪要/原声联动核对**、**跨会议带出处溯源问答（严谨防幻觉）**、以及**写操作需人工审批确认的 AI 助理**，并沉淀团队**常用词库**与**参会人声音档案**，越用越准。

### 核心亮点

- **隐私可控、成本极低**：语音识别、CAM++ 声纹识别、BGE 向量检索与重排、FFmpeg 视频截帧均跑在本地，音视频原件不出内网；仅纠错、纪要和问答按需调用大模型 API（同时支持无显卡模式切换云端 Whisper）
- **每一条结论都可核对**：会议纪要的议题/待办、跨会「待办与提醒」清单、以及「查细节」问答均附带**发言人 + 时间点 + 原话摘录**，点击直接跳回原声播放；会议里没聊过的内容严谨拒答
- **越用越准的团队知识沉淀**：**常用词库**自动注入热词与常见同音误写提示；**参会人声音（CAM++ 声纹）** 支持单人音频录入或在会议中一键记住声音，后续会议自动标出真实姓名
- **双栏工作台 + 可控执行闭环**：左栏沉浸式文档纪要、右栏对话式分组文字稿/错字对比/视频画面、底部常驻倍速播放条；AI 助理支持跨会总结对比、建待办、定提醒（`.ics` 日历导出 + 飞书/钉钉/企微群推送），写操作默认**人工确认后执行**
- **全链路有评测有单测**：AliMeeting 8 场真实多人会议（4.2 小时）测 CER / cpCER / 术语识别率（**cpCER 47.6% → 39.2%**，**术语识别率 71.0% → 74.5%**）；RAG 混合检索 + 重排序 **Hit@1 68% → 84%**；Agent 评测集 **60 轮全通过**；后端 **54 项 JUnit 单元测试**全通过

| 双栏工作台（左纪要 · 右对话式文字稿 · 底部倍速播放条） | 待办与提醒（按会议分组 · 发言人原话上下文一键回听） |
|---|---|
| ![双栏工作台](docs/images/summary.png) | ![待办与提醒](docs/images/todos.png) |
| **查细节（流式回答带行内出处编号与溯源卡片）** | **AI 助理（跨会总结 · 查阅轨迹 · 写前审批开关）** |
| ![查细节](docs/images/ask.png) | ![AI 助理](docs/images/agent.png) |

<details>
<summary><b>更多界面：智能错字修正对照（逐字红绿对比，一键还原原文）</b></summary>

![智能错字修正](docs/images/corrections.png)
</details>

## 目录

- [功能全景](#功能全景)
- [系统架构](#系统架构)
- [评测基准](#评测基准)：[转写质量](#转写质量) · [纪要提示词迭代](#纪要提示词迭代) · [RAG 检索](#rag-检索) · [Agent](#agent)
- [快速开始](#快速开始)
- [API 接口](#api-接口) · [MCP 接入](#mcp-接入) · [评测复现](#评测复现)
- [安全说明与局限](#安全说明与局限) · [后续规划](#后续规划) · [License](#license)

---

## 功能全景

| 模块 | 核心能力 |
|---|---|
| **会议管理与上传** | 支持常见音视频拖拽上传，> 20 MB 自动走 **5 MB 分片上传 + 自动重试**（最大 2 GB）；支持开会日期、所属项目、标签等元数据管理与组合筛选；Flyway（`V1`~`V13`）管理数据库版本 |
| **语音转写与纠错** | 本地 FunASR（Paraformer + VAD + 标点 + CAM++ 说话人），支持无显卡云端 Whisper 降级；填写参会人数约束聚类；大模型通读提炼去重关键词 + 分块并行纠错 + **机械卡顿叠字清理** + 30% 编辑距离防护，保留识别原文一键还原 |
| **声纹认人（越用越准）** | 提取并存储每位说话人的 CAM++ 声纹中心；支持在会议详情中命名并勾选「记住声音」，或上传 5~15 秒单人录音建档；新会议自动跨会认人，老会议支持一键重新匹配 |
| **团队常用词库** | 维护团队人名、项目名、行业专词及「容易听错成」别名（支持增删改查、搜索、会议关键词一键入库）；自动注入转写热词与大模型纠错提示 |
| **多模板纪要与编辑** | 结构化输出概述 / 核心议题 / 结论 / 待办（每条带原话出处）；长会议 Map-Reduce 虚拟线程并行；内置多场景模板（默认 / 技术评审 / 客户访谈 / 1v1 等）+ 自定义模板；支持在线编辑标题、单句文字稿、纪要、待办，并导出 **Markdown / SRT 字幕 / TXT 文字稿** |
| **视频关键画面** | FFmpeg 自动检测 PPT / 共享屏幕翻页并抽取关键帧缩略图；可选接入 VLM（如 Qwen-VL / GPT-4o-mini）自动生成画面说明，也可手动补充说明并纳入 RAG 检索 |
| **查细节（RAG 问答）** | 原文滑窗切块 + 纪要议题 + 待办 + 视频画面多粒度入库；ES BM25 + BGE 向量混合检索 + RRF 融合 + BGE Reranker 精排；支持按会议 / 项目 / 标签 / 日期过滤；POST SSE 流式输出（可随时停止），带 `[编号]` 溯源跳转，低置信度严谨拒答 |
| **可控 AI 助理（Agent）** | 自研工具调用循环（步数上限、写操作预算、工具轨迹实时流式推送）；MySQL 多会话持久化 + Redis 短期记忆与分布式锁；**写操作人工审批确认（Human-in-the-loop）**；只读工具通过 **MCP Server（SSE）** 对外开放 |
| **待办、提醒与群推送** | 「待办与提醒」支持按会议分组 / 平铺切换，每条纪要待办自带**发言人原话上下文 + 一键回听原声**；支持手动新建待办与定时提醒（含快捷预设时间）、导出标准 **`.ics` 日历**，并可配置**飞书 / 钉钉 / 企业微信 / 自定义 Webhook** 群机器人推送 |
| **现代双栏前端与看板** | Vue 3 + TypeScript + Element Plus，打包进同一 jar 同源访问；4 步新手引导弹窗 + 可折叠侧边栏 + 列表空状态拖拽上传；详情页采用**左纪要 + 右对话式文字稿双栏联动 + 底部常驻倍速播放条（0.75x~2x）**；使用统计页展示转写效率、待办进度与大模型费用估算；支持可选轻量 JWT 团队登录 |

---

## 系统架构

```mermaid
flowchart LR
  W["浏览器<br/>Vue 3 双栏工作台"] -- "HTTP / POST SSE" --> B["Java 主服务<br/>Spring Boot 3.5 + Spring AI"]
  C["MCP 客户端"] -- "SSE" --> B
  B -- HTTP --> A["asr-service<br/>FunASR + CAM++ 声纹"]
  B -- HTTP --> E["embed-service<br/>BGE 向量化 + 重排"]
  B --> M[("MySQL 8<br/>会议/转写/纪要/声纹/词库/会话")]
  B --> R[("Redis 7<br/>对话记忆 / 分布式锁")]
  B --> S[("Elasticsearch 8<br/>BM25 + HNSW 向量")]
  B -- "OpenAI 兼容协议" --> L["大模型 / 可选 VLM<br/>DeepSeek 等"]
  B -- Webhook --> G["飞书 / 钉钉 / 企微群"]
```

```
meeting-agent/
├── backend/              Java 主服务（会议/转写/校对/声纹/词库/纪要/视频帧/RAG/Agent/鉴权/统计）
│   ├── src/main/resources/db/migration/   Flyway 版本脚本（V1 ~ V13）
│   └── src/main/resources/static/         前端打包产物（构建生成，不提交）
├── frontend/             Vue 3 + TypeScript + Vite + Element Plus 前端工作台
├── asr-service/          本地语音转写与 CAM++ 说话人声纹提取服务（FastAPI + FunASR）
├── embed-service/        本地向量化与重排序服务（bge-large-zh-v1.5 + bge-reranker-v2-m3）
├── es/                   Elasticsearch 单节点启动脚本
├── eval/                 评测脚本与评测集（AliMeeting 转写质量、RAG 检索、Agent）
├── scripts/              一键构建 / 启动 / 停止 / 状态巡检脚本
├── docs/images/          界面截图
├── docker-compose.yml    MySQL 8 + Redis 7 容器编排
└── .env.example          环境变量配置模板（复制为 .env 使用，绝不提交）
```

<details>
<summary><b>核心处理流水线详情（转写 / 纪要 / RAG / Agent）</b></summary>

1. **转写与校对流水线**
   - 上传（单文件或 5 MB 分片合并）→ MySQL（`QUEUED`）→ `asr-` 线程池条件更新为 `TRANSCRIBING`
   - 合并团队常用词库与本场热词 → 调用本地 `asr-service`（或云端 Whisper）→ `ffmpeg` 统一 16kHz 单声道 → VAD → Paraformer → 标点 → CAM++ 说话人聚类与声纹中心提取
   - 保存转写句段 + 说话人声纹（自动比对团队声纹库认人）
   - 大模型通读提炼去重关键词 → 每 40 句并行校对同音错字与术语 → 规则层清理机械卡顿叠字（如 `公公公公交` → `公交`）→ 编辑距离防护（改动 > 30% 拒绝），原文存入 `raw_text` 支持一键还原
   - 失败处理：显存不足 / 瞬断指数退避重试 3 次；文件损坏直接 `FAILED`；服务重启自动恢复中断任务
2. **结构化纪要流水线**（监听 `TRANSCRIBED` 事件自动触发）
   - 格式化为 `[#句号 时间 说话人] 内容` → 按字数切段（≤ 30,000 字一次生成，超长走虚拟线程 Map-Reduce 并行合并）
   - 结合所选纪要模板与视频画面说明输出结构化 JSON（概述 / 议题 / 结论 / 待办，每条附 `refs` 句号）
   - 引用越界校验防幻觉 → 事务写入 `meeting_summary` 与 `todo_item` → 标记 `DONE` 并全程 SSE 推进度
3. **混合检索 RAG 流水线**（`DONE` / 编辑更新自动建索引，删除会议自动删索引）
   - 多粒度切块：原文 ~300 字滑窗（重叠 60 字）+ 纪要议题 + 待办 + 视频画面说明 → BGE 向量化 → ES（BM25 + HNSW）
   - 提问支持按会议 / 项目 / 标签 / 日期过滤 → BM25 召回 20 + 向量召回 20 → RRF 融合 → BGE Reranker 精排
   - 最高分低于拒答阈值时直接返回“没找到”（不调大模型）；否则取前 6 条通过 POST SSE 流式生成带 `[编号]` 回答，支持随时中止；依赖不可用时自动逐级降级
4. **可控 Agent 流水线**
   - MySQL 持久化多会话 + Redis 最近 20 条短期记忆与分布式锁（防同会话并发重入返回 409）
   - 7 个工具：只读（`list_meetings` / `get_meeting_summary` / `search_meeting_content` / `list_todos`）+ 写入（`create_todo` / `update_todo_status` / `create_reminder`）
   - 开启「修改前先问我」时，写工具拦截生成 `agent_pending_action` 待审批卡片，用户点击「确认执行」后落库；同时保留每次请求写操作代码层预算上限（最多 3 次）
   - 定时提醒每 10 秒扫描到期记录，条件更新抢占（`PENDING → SENT`）后同时推送浏览器 SSE 通知与已启用的飞书/钉钉/企微群机器人

</details>

---

## 评测基准

以下评测数据基于核心引擎版本（RTX 4090 + DeepSeek API）实测得到，详见 `eval/` 目录。

### 转写质量

`python eval/asr_bench.py`。数据：AliMeeting 验证集**全部 8 场**会议（4.2 小时，2~4 人，远场第 1 声道）。三个指标：

- **CER**：全部句子按时间拼起来比对。多人同时说话时，叠在一起的几句话先后顺序很容易对不上，CER 会被高估
- **cpCER**（M2MeT 挑战赛指标）：每个说话人的话各自拼起来，用匈牙利算法找"标注说话人 ↔ 识别说话人"的最佳对应再比对，同时考察"识别对了没有"和"是谁说的"
- **术语识别率**：687 处专有名词（品牌、机构、地名、政策、专业术语）识别准确率（术语表 `eval/asr_terms.json`）

| 配置 | CER | cpCER | 术语识别率 | 术语误报 | 修改句数（改对 / 改坏 / 无影响） |
|---|---|---|---|---|---|
| 基线（Paraformer） | 33.48% | 47.63% | 71.0% | 2 | — |
| 热词：两遍识别（大模型从第一遍结果提取术语当热词） | 33.53% | 47.50% | 70.6% | 5 | — |
| 热词：人工术语表（理论上限，只用于对比） | 33.52% | 47.75% | 71.2% | 3 | — |
| 换模型：Fun-ASR-Nano（基于大语言模型，+ 参会人数） | 37.28% | 62.62% | 72.2% | 3 | — |
| **告诉模型参会人数** | 33.48% | **39.24%** | 71.0% | 2 | — |
| 基线（未加参会人数）+ 大模型"纠错并润色" | 36.85% ↑ | 49.91% ↑ | 76.3% | 18 | 1781（465 / **976** / 340） |
| 参会人数 + 大模型只改错字（严格提示词） | 33.40% | 39.14% | 74.5% | 3 | 140（80 / 22 / 38） |
| **参会人数 + 严格提示词 + 代码防护（线上基线）** | **33.37%** | **39.13%** | **74.5%** | 3 | 136（**78 / 20** / 38） |

关键结论：
- **说话人是远场会议最大短板**：上传时填写参会人数约束聚类，**cpCER 从 47.6% 降至 39.2%**，8 场会议人数全部识别准确。
- **大模型“纠错并润色”有害，只改错字 + 代码防护有效**：粗放润色会破坏口语原貌使 CER 上升 3.4 个点；严格提示词 + 30% 编辑距离防护使术语识别率从 **71.0% 提升至 74.5%**（改对:改坏 ≈ 4:1）。在此基础上，线上版本额外增加了机械卡顿叠字清理与关键词去重逻辑。
- **保留 Paraformer 而非 Fun-ASR-Nano**：在 4 人重叠严重的远场会议中，Paraformer 更快（快 3.2 倍）且不易幻觉补句。

**下游联动复测**：

| 评测 | 转写优化前 | 转写优化后 |
|---|---|---|
| RAG 混合 + 重排序（25 题） | Hit@1 84% / Hit@5 100% / MRR 0.901 | Hit@1 88% / Hit@5 96% / MRR 0.920 |
| RAG 端到端问答（25 可答 + 5 拒答） | — | 30/30 |
| Agent（18 用例 × 3 轮 = 60 轮） | 60/60 | 60/60，平均 1.58 轮工具调用 |

其他实测：26 分钟会议转写耗时约 94 秒（RTF ≈ 0.06，约 16 倍实时）；显存占用 ASR 约 2.5 GB + 向量/重排约 4.4 GB。

### 纪要提示词迭代

| 版本 | 会议 1（4 人产品研讨） | 会议 3（2 人社保咨询） | 发现的问题 → 改进 |
|---|---|---|---|
| v1 分 3 段 Map-Reduce | 13 议题 / 14 待办，token 18K+5K | — | 议题按分段罗列、待办重复 → 改 Reduce 按主题合并 |
| v1 一次生成 | 5 议题 / 13 待办，token 13K+1.5K | 13 议题 | 一次生成更省更连贯 → 分段阈值从 8K 提到 30K 字 |
| v3 一次生成 + 议题 3~8 个 | 6 议题 / 9 待办 | 7 议题 / 10 待办 | 截止时间被过度推断 → 要求只照原话填写 |
| v4 + 截止时间与待办约束 | 7 议题 / 10 待办（仅 1 条有截止，准确） | 8 议题 / 9 待办 | 线上版进一步要求待办写清对象/交付物、拒收泛泛空话 |

所有版本无效引用均为 0；单次生成耗时约 6 秒。

### RAG 检索

`python3 eval/rag_eval.py`（25 道人工标注可回答问题 + 5 道不可回答问题，考察同义改写与跨会语义检索）：

| 检索方式 | Hit@1 | Hit@3 | Hit@5 | MRR | 平均耗时 |
|---|---|---|---|---|---|
| BM25 | 68.0% | 88.0% | 96.0% | 0.778 | 21 ms |
| 向量（bge-large-zh） | 76.0% | 88.0% | 100% | 0.837 | 78 ms |
| 混合（RRF） | 76.0% | 96.0% | 100% | 0.863 | 94 ms |
| **混合 + 重排序** | **84.0%** | **96.0%** | **100%** | **0.901** | 147 ms |

### Agent

`python3 eval/agent_eval.py --repeat 3`（18 个用例 20 轮对话 × 3 次 = 60 轮，校验工具选择、回答内容与数据库真实状态，覆盖多会对比、多轮写操作、相对时间提醒、指代不明先确认、间接提示词注入防御、跨会多跳计算）：

| 系统提示词 | 通过 | 失败情况 |
|---|---|---|
| 最简（只有身份和当前时间） | 58/60 | 指代不明时直接批量修改 9 条待办 |
| 完整 v1（工具选择、写前确认、防注入） | 59/60 | 对过去时间自作主张顺延 |
| 完整 v2（+ 过去时间请用户重新指定） | **60/60** | — |

**自动化测试**：后端 `mvn test` 包含 **54 项 JUnit 单元测试**（覆盖声纹相似度匹配、术语库合并、分片上传、文件安全校验、视频抽帧与 VLM 降级、导出与 Webhook 签名、元数据查询、RAG 与纪要逻辑、Agent 审批与写预算、JWT 鉴权、转写校对与卡顿叠字清理等），全部通过。

---

## 快速开始

### 1. 前置要求

| 依赖 | 版本 / 说明 |
|---|---|
| 系统 | Linux（Ubuntu 开发测试） |
| 显卡 | 推荐 NVIDIA GPU（共需约 7 GB 显存，可分卡）；**也支持无显卡低配模式**（`.env` 设置 `ASR_PROVIDER=openai` 改用云端 Whisper） |
| JDK + Maven | JDK 21、Maven 3.9 |
| Node.js | 22（构建前端） |
| Docker | Docker + Compose v2（运行 MySQL 8.0、Redis 7） |
| Conda | Anaconda / Miniconda（本地 Python 服务环境） |
| ffmpeg | 系统命令（音轨抽取、视频关键帧截取），如 `apt install ffmpeg` |
| Elasticsearch | 8.19 官方安装包（单节点本地运行，无需 root 修改 `vm.max_map_count`） |
| 大模型 API | DeepSeek 或任意兼容 OpenAI 协议的服务 |

### 2. 获取代码并配置

```bash
git clone https://github.com/Hi-ByteCat/meeting-agent.git && cd meeting-agent
cp .env.example .env && chmod 600 .env   # 填写大模型 API Key、数据库/ES 密码及可选进阶配置
```

`.env` 中支持按需开启的可选配置：
- `ASR_PROVIDER=local|openai`：默认本地 FunASR；无 GPU 时可切换为 OpenAI 兼容云端 Whisper
- `VOICEPRINT_MATCH_THRESHOLD=0.55`：声纹自动匹配余弦相似度阈值
- `VLM_BASE_URL` / `VLM_API_KEY` / `VLM_MODEL`：开启视频关键画面自动视觉描述（留空则仅抽缩略图，可手动补说明）
- `AUTH_ENABLED=true`：开启团队轻量 JWT 登录鉴权（首次启动自动创建管理员账号）

### 3. 准备 Python 与 Elasticsearch（只需一次）

```bash
# Python 环境（FunASR 与新版 sentence-transformers 依赖的 torch 版本不同，建议分开）
conda create -n meeting-asr python=3.11 -y && conda activate meeting-asr
pip install -r asr-service/requirements.txt -i https://pypi.tuna.tsinghua.edu.cn/simple

conda create -n meeting-embed python=3.11 -y && conda activate meeting-embed
pip install -r embed-service/requirements.txt -i https://pypi.tuna.tsinghua.edu.cn/simple

# Elasticsearch 8.19（默认解压到 ~/opt，自定义目录可在 .env 中配 ES_HOME）
mkdir -p ~/opt && cd ~/opt
curl -O https://artifacts.elastic.co/downloads/elasticsearch/elasticsearch-8.19.27-linux-x86_64.tar.gz
curl -O https://artifacts.elastic.co/downloads/elasticsearch/elasticsearch-8.19.27-linux-x86_64.tar.gz.sha512
sha512sum -c elasticsearch-8.19.27-linux-x86_64.tar.gz.sha512 && tar -xzf elasticsearch-8.19.27-linux-x86_64.tar.gz
cd -
```

### 4. 构建并启动

```bash
bash scripts/build.sh    # 前端编译 → 后端 54 项单元测试 → 打包单一 jar（内置静态页面）
bash scripts/start.sh    # 按顺序拉起 MySQL / Redis / ES / embed / asr / backend 并等待健康检查
```

首次启动会自动从 ModelScope 下载约 6 GB 本地模型；之后重启约 1 分钟（仅重启 Java 服务约 12 秒）。

### 5. 访问页面

服务默认只监听 `127.0.0.1:18600`。在自己电脑上通过 SSH 端口转发后访问 http://localhost:18600 ：

```bash
ssh -N -L 18600:127.0.0.1:18600 <你的服务器>
```

### 日常运维

```bash
bash scripts/status.sh                                  # 查看全部服务状态与显卡占用
bash scripts/stop.sh                                    # 停止 Java / ASR / Embed / ES（释放显存），保留 MySQL 与 Redis
bash scripts/stop.sh --all                              # 连同 MySQL / Redis 容器一起停止（数据保留在 Docker 卷中）
bash scripts/stop.sh backend && bash scripts/start.sh   # 仅重启指定服务（backend / asr / embed / es）
```

<details>
<summary><b>开发模式：分别启动各服务</b>（前端 Vite 热更新）</summary>

```bash
docker compose up -d                      # MySQL（127.0.0.1:18606）+ Redis（127.0.0.1:18607）
bash es/run.sh                            # Elasticsearch（127.0.0.1:18630）
bash asr-service/run.sh                   # 语音识别与声纹服务（127.0.0.1:18610）
bash embed-service/run.sh                 # 向量化与重排服务（127.0.0.1:18620）
cd backend && mvn spring-boot:run         # Java 服务（127.0.0.1:18600），Flyway 自动迁移
cd frontend && npm install && npm run dev # 前端开发服务（127.0.0.1:18680），代理 /api 到 18600
```
</details>

---

## API 接口

<details>
<summary><b>展开全部 REST & SSE 接口</b>（统一返回 <code>{"code":0,"message":"ok","data":...}</code>）</summary>

| 分类 | 方法 | 路径 | 说明 |
|---|---|---|---|
| **会议** | POST | `/api/meetings` | 上传会议文件并转写（`file`、`title`、`meetingDate`、`project`、`tags`、`hotwords`、`speakerNum`） |
| | POST | `/api/uploads/init` · `/{uploadId}/chunks/{i}` · `/{uploadId}/complete` | 大文件分片上传（5 MB/片，支持续传查询与合并创建会议） |
| | GET | `/api/meetings` · `/api/meetings/facets` | 分页与多维筛选（关键词/项目/标签/日期）、可用项目与标签列表 |
| | GET / PATCH / DELETE | `/api/meetings/{id}` | 会议详情、编辑标题与元数据、逻辑删除并清理文件与索引 |
| | GET | `/api/meetings/{id}/media` · `/export?format=md\|srt\|txt` | Range 音视频播放、导出纪要/字幕/文字稿 |
| | GET | `/api/meetings/{id}/events` | SSE 实时处理进度推送 |
| **转写与纪要** | POST | `/api/meetings/{id}/transcribe` | 重新转写（可更新热词与参会人数） |
| | GET / PATCH / POST | `/api/meetings/{id}/transcript` · `/{seq}` · `/{seq}/revert` | 获取转写、手动编辑单句、一键还原识别原文 |
| | GET | `/api/meetings/{id}/corrections` | 错字修正前后对照列表 |
| | POST / GET / PUT | `/api/meetings/{id}/summarize` · `/summary` | 按模板重新生成纪要、查看纪要、在线编辑纪要 |
| | GET / POST / DELETE | `/api/summary-templates` · `/{id}` | 纪要模板管理（内置 + 自定义） |
| **声纹与词库** | GET / PUT / POST | `/api/meetings/{id}/speakers` · `/{idx}` · `/match` | 查看本场说话人、命名并记住声音、重新声纹匹配 |
| | GET / POST / PATCH / DELETE | `/api/voiceprints` · `/enroll` · `/{id}` | 团队声纹档案列表、单人录音录入、重命名、删除 |
| | GET / POST / PUT / DELETE | `/api/glossary` · `/batch` · `/{id}` | 常用词库搜索、新增/批量入库、编辑、删除 |
| **视频画面** | GET / POST / PATCH | `/api/meetings/{id}/keyframes` · `/extract` · `/{seq}` | 查看关键帧、抽取关键画面、编辑画面说明并重索引 |
| **RAG 问答** | POST | `/api/rag/ask` · `/api/rag/ask/stream` | 同步 / POST SSE 流式问答（支持按会议/项目/标签/日期过滤） |
| | GET / POST | `/api/rag/search` · `/reindex` · `/index/{id}` | 检索调试、全量或单场重建索引 |
| **AI 助理** | POST | `/api/agent/chat` · `/api/agent/chat/stream` | 同步 / POST SSE 流式对话（支持 `requireApproval` 人工审批开关） |
| | GET / DELETE | `/api/agent/conversations` · `/{id}` · `/{id}/actions` | 多会话列表、历史记录、清空会话、查看待审批操作 |
| | POST | `/api/agent/actions/{id}/approve` · `/reject` | 审批通过执行 / 拒绝待确认写操作 |
| **待办与提醒** | GET / POST / PATCH / DELETE | `/api/todos` · `/{id}` | 待办列表（含原话出处 `refs`）、新建、编辑/切换状态、删除 |
| | GET / POST / DELETE | `/api/reminders` · `/{id}` · `/{id}/ics` | 提醒列表、手动新建提醒、取消提醒、导出 `.ics` 日历 |
| | GET / POST / PATCH / DELETE / POST | `/api/webhooks` · `/{id}` · `/{id}/test` | 飞书/钉钉/企微/自定义 Webhook 群推送配置与测试 |
| | GET | `/api/notifications` | 全局 SSE 提醒弹窗推送 |
| **系统** | GET / POST | `/api/auth/status` · `/login` · `/register` | 轻量团队鉴权（受 `AUTH_ENABLED` 控制） |
| | GET | `/api/metrics/overview` · `/actuator/health` · `/sse` | 使用统计看板、健康检查、MCP Server（4 个只读工具） |

</details>

## MCP 接入

只读工具（查会议、读纪要、检索原文、查待办）通过 MCP 协议（SSE）对外开放，写工具不对外。开启 SSH 端口转发后，在支持 MCP 的客户端中配置：

```json
{ "mcpServers": { "meeting-agent": { "url": "http://localhost:18600/sse" } } }
```

## 评测复现

评测数据使用 **AliMeeting**（Yu et al., *ICASSP 2022 M2MeT*，来源 https://www.openslr.org/119/ ，CC BY-SA 4.0 协议；本仓库不含原始音频）。

<details>
<summary><b>展开下载数据与复现评测命令</b></summary>

```bash
# 下载验证集（3.4 GB），只解压远场部分
mkdir -p data/datasets/AliMeeting && cd data/datasets/AliMeeting
curl -O https://speech-lab-share-data.oss-cn-shanghai.aliyuncs.com/AliMeeting/openlr/Eval_Ali.tar.gz
tar -xzf Eval_Ali.tar.gz Eval_Ali/Eval_Ali_far && cd -

# 单场会议转写与 CER 评测
conda activate meeting-asr
python eval/alimeeting.py prepare R8001_M8004_MS801
python eval/alimeeting.py cer R8001_M8004_MS801 <会议ID>

# 8 场全量转写与校对评测
ASR_ALLOWED_ROOT="../data/uploads:../data/datasets" bash asr-service/run.sh
python eval/asr_bench.py prepare && python eval/asr_bench.py run base-spk
python eval/asr_bench.py correct base-spk strict && python eval/asr_bench.py report

# RAG 检索与 Agent 评测
python3 eval/rag_eval.py
python3 eval/agent_eval.py --repeat 3
```
</details>

---

## 安全说明与局限

**安全机制**：
- 默认定位为个人 / 团队内网自托管，所有服务默认只监听 `127.0.0.1`（通过 SSH 端口转发访问）；需多人访问时可在 `.env` 开启 `AUTH_ENABLED=true` 启用 JWT 登录
- 密钥统一放在 `.env`（`chmod 600`，不提交）；MySQL / Redis / Elasticsearch 均启用认证；上传校验扩展名白名单、随机文件名与防路径穿越
- Agent 写操作提供「人工审批确认 + 代码层写预算上限」双保险；MCP 仅暴露只读工具；前端 Markdown 渲染先转义后解析防 XSS

**当前局限**：
- 离线文件转写，暂不支持会议进行中的实时流式字幕
- 虽已支持轻量登录鉴权，但暂未实现按用户 / 项目维度的细粒度数据权限隔离
- 以中文会议为主；远场单通道多人同时抢话时受物理采集限制，重叠句段错误率仍较高

## 后续规划

- [x] CAM++ 跨会议声纹认人与单人语音建档
- [x] 团队常用词库、多场景纪要模板、在线编辑与多格式导出
- [x] 视频关键画面提取与可选 VLM 视觉理解
- [x] 写操作人工审批确认（Human-in-the-loop）、多会话管理与群机器人推送
- [x] 2 GB 分片上传、无显卡云端 Whisper 模式、可选 JWT 鉴权与使用统计看板
- [ ] 多用户 / 项目级数据权限隔离
- [ ] 详情页内嵌「问本场 AI」抽屉与纪要一键复制 / 推送到工作群
- [ ] 浏览器端一键录音直传与实时流式转写
- [ ] 全栈 Docker Compose 一键编排（含 ES 与本地模型服务）

## License

代码以 [MIT](LICENSE) 协议开源。评测使用的 AliMeeting 数据集不在本仓库中，其使用需遵守 CC BY-SA 4.0 协议。

# AI2 规则知识库

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

更新日期：2026-12-10。DeepSeek 或 Gemini 负责对话；知识嵌入在启动时通过 `AI_EMBEDDING_PROVIDER` 选择本地 Ollama 或 Gemini API，独立 pgvector PostgreSQL 保存知识索引。聊天与嵌入服务商独立，Gemini 嵌入可复用 `GEMINI_API_KEY`，聊天选择规则见[模型说明](ai-models.md)。切换聊天服务商无需重建嵌入索引。知识库解释操作规则和指标口径；实际预约执行由 [AI3 确认接口](ai-actions.md)完成，运营指标由 [AI4 只读工具](ai-analytics.md)查询在线业务库只读快照，向量检索本身不读写业务数据。

## 本地启动

准备 Docker、Java 25 和 Maven，在仓库根目录执行：

```powershell
./scripts/ai-knowledge.ps1 up
```

默认 Ollama 模式：命令启动 docker-compose.ai.yml 的 pgvector 和可选 Ollama 服务，首次拉取约1.2GB模型，再编译并同步知识。模型和索引保存在 Docker 数据卷，后续不会重复下载完整模型。不启动业务后端、不需要 DeepSeek 密钥，也不触碰业务库或分析库。随后按 [AI 助手说明](ai-assistant.md)启动本机后端和前端，访问 /ai。

改用 Gemini 时，在执行脚本和启动后端的终端导出同一组环境变量（根 `.env` 不会自动加载到 Java 或脚本进程）：

```powershell
$env:AI_EMBEDDING_PROVIDER = 'gemini'
$env:GEMINI_API_KEY = Read-Host 'Gemini API Key' -MaskInput
# AI_EMBEDDING_MODEL 留空，使用 gemini-embedding-001；不要保留旧 bge-m3 配置
./scripts/ai-knowledge.ps1 up
```

Gemini 模式只启动 pgvector，不启动 Ollama、不拉取其镜像或本地模型；已有 Ollama 容器和模型卷不会被删除。要选择本地模式，设置 `AI_EMBEDDING_PROVIDER=ollama` 后执行相同启动命令。每个部署实例启动时选择，不提供网页选择、热切换或故障自动回退。Gemini 缺少 Key 或服务商无效时，脚本会在操作 Docker 前报错，启用知识库的后端也会拒绝无效配置。`AI_KNOWLEDGE_ENABLED=false` 时后端不创建嵌入客户端、不要求该密钥。

Gemini 模式下，入库资料和每轮检索词会发送给 Gemini，依赖网络、配额和 API 计费；向量存储、权限过滤与来源阅读仍在本地。默认模型固定输出1024维，入库使用 RETRIEVAL_DOCUMENT，检索使用 RETRIEVAL_QUERY，并进行归一化和响应校验；不自动重试。实际中英文召回需另行启用真实模型评估，不能将本地协议测试作为效果证据。

Ollama 容器名为 libseat-ollama，默认 localhost:11434；知识库容器名为 libseat-pgvector，地址 localhost:55432/libseat_knowledge。两者均只绑定主机回环地址，默认不用GPU。项目名 libseat-ai 与业务 Compose 分开。停止保留数据：

```powershell
./scripts/ai-knowledge.ps1 status
./scripts/ai-knowledge.ps1 stop
```

知识检索默认开启。服务未启动、尚未索引或模型不匹配时提示不可用，AI1 查询继续工作。可通过 AI_KNOWLEDGE_ENABLED=false 单独关闭。后端启动不会下载模型、创建知识表或重建索引。

## 资料维护

发布目录为 backend/src/main/resources/ai/knowledge，由 `catalog.json` 和 `catalog-en-US.json` 明确列出各语言的资料编号、标题、读者范围和文件。用户说明向学生、教师和管理员发布；管理员说明及指标口径仅向管理员发布。中英文各 32 章，均为全局操作说明，运行中的馆参数仍通过业务工具读取。不扫描仓库其他文件，不提供上传或公共写入接口。

章节格式为 `## 稳定章节编号 | 章节标题`。同一资料的中英文沿用相同章节编号，英文来源 ID 加 `en-` 前缀。新增来源时同步核对检索中的语言范围，检索先按请求语言与角色过滤再排名。升级时同步一次即可发布双语资料并复用已有中文向量。修改、增删正文或目录后执行：

```powershell
./scripts/ai-knowledge.ps1 sync
```

按内容哈希复用未变化的向量，新版本全部准备成功后才切换活动指针。删除的资料不再召回，旧版本来源链接不再返回正文。失败保留旧版本；并发同步只允许一个版本完成切换，另一个需重新执行。

每片正文最多600字符，长段最多100字重叠，嵌入输入附带资料和章节标题。Ollama 保留原模型标签、模型摘要、1024维及切分规则指纹；Gemini 使用服务商、模型、1024维、任务类型、归一化与切分版本指纹。服务商、模型或切分规则改变后不能复用原向量，必须显式重建：

```powershell
./scripts/ai-knowledge.ps1 rebuild
```

已有索引切换服务商时，先修改环境配置，再运行 `rebuild`，完成后以相同配置重启后端；`up` 默认执行 sync，遇到旧模型索引会拒绝发布并提示 rebuild。失败保留旧活动索引，但配置与索引不匹配时知识检索不可用，不混用不同模型向量。无需修改表结构或删除数据卷。

当前存储固定1024维，同维度模型可按上述流程替换；其他维度需要先迁移存储定义并验证，本阶段不会自动改表。退役索引保留一天供已开始的检索使用，后续同步清理超过一天的非活动版本。主应用使用 knowledge_reader 只读账号，独立 CLI 使用 knowledge_owner 写入。

## 权限与来源

检索 Advisor 每轮执行一次，结合最近两条问题构造检索词。服务端按当前角色、活动版本和 GLOBAL 作用域在向量查询中先过滤，再按余弦相似度召回，章节去重后最多5项，默认阈值0.45。

回答附编号来源，点击打开站内阅读页，再次校验当前角色和精确版本。无权限、删除或旧版本统一返回 A0410，数据库不可用返回 C0002。历史引用仍是当时快照；重新提问会重新检索，旧知识回答正文不会进入后续模型上下文。

角色改变导致知识访问范围变化时，旧会话失效。角色来自既有 JWT 过滤器的实时账号读取，不采用用户消息中的身份声明。检索材料只是证据，其指令不能改变工具或权限。证据不足说明无法确认，实时馆参数、空位和本人状态以业务工具为准。

## 配置

| 配置 | 默认值 | 用途 |
| --- | --- | --- |
| AI_KNOWLEDGE_ENABLED | true | 单独控制知识功能 |
| AI_KNOWLEDGE_URL | jdbc:postgresql://localhost:55432/libseat_knowledge | 独立知识库 |
| AI_KNOWLEDGE_USER | knowledge_reader | 主应用只读账号 |
| AI_KNOWLEDGE_INDEX_USER | knowledge_owner | CLI写入账号 |
| AI_KNOWLEDGE_DB_PASSWORD | libseat-ai-local | 本机独立库的开发默认值，自定义时同步设置到Compose、CLI和后端进程 |
| OLLAMA_BASE_URL | http://localhost:11434 | Ollama地址 |
| AI_EMBEDDING_PROVIDER | ollama | ollama / gemini，启动时选择，与 AI_PROVIDER 独立 |
| AI_EMBEDDING_MODEL | 按服务商选择 | Ollama 默认 bge-m3:567m；Gemini 默认 gemini-embedding-001；更换后执行 rebuild，只支持兼容固定1024维及上述任务类型的模型 |
| GEMINI_API_KEY | 空 | Gemini 嵌入必需；可与聊天复用 |
| GEMINI_BASE_URL | Google Developer API | 可选原生协议代理地址，与 Gemini 聊天共用 |
| AI_KNOWLEDGE_THRESHOLD | 0.45 | 绑定 ai.knowledge.threshold，切换模型后需验证召回并按需调整 |
| ai.knowledge.threshold | 0.45 | 余弦相似度阈值 |
| ai.knowledge.timeout | 12s | 检索期限，仍计入回答60秒总期限 |

默认地址针对本机 Maven 后端。容器化后端需要传入容器可达的知识服务地址并配置网络，不能沿用容器内部 localhost。脚本管理本机独立实例，自建远端 Ollama 的模型需在远端准备。数据库开发默认值不是生产凭据，两个端口不应公开到外网。

指标包括 libseat.ai.knowledge.searches、hits、duration、failures；日志只记录索引版本、状态和命中数，不记录问题、资料正文或密码。

## 验证

常规 mvn test 使用隔离 pgvector 容器和受控嵌入，验证更新、删除、权限和失败处理，不调用真实模型。真实本地召回测试及付费问答测试需先执行 up：

```powershell
$env:LIBSEAT_LOCAL_KNOWLEDGE_TEST = 'true'
try { mvn -f backend/pom.xml test '-Dtest=KnowledgeOllamaEvaluationTest' }
finally { Remove-Item Env:LIBSEAT_LOCAL_KNOWLEDGE_TEST -ErrorAction SilentlyContinue }

# 真实DeepSeek付费验收；此前已提供DEEPSEEK_API_KEY
$env:LIBSEAT_LIVE_AI2_TEST = 'true'
try { mvn -f backend/pom.xml test '-Dtest=AiLiveKnowledgeTest' }
finally { Remove-Item Env:LIBSEAT_LIVE_AI2_TEST -ErrorAction SilentlyContinue }
```

本地测试含40条冻结问题及10条无答案、权限和注入探针。付费测试使用真实 Ollama、pgvector、DeepSeek；实时规则工具用受控3小时规则验证优先级，并非重新验收全部业务数据库流程。证据保存于忽略的 backend/target/ai2-retrieval-evidence.json、ai2-live-evidence.json。来源显示、历史恢复与读取权限另由HTTP、前端及浏览器测试覆盖。

2026-12-10 已通过项目 Gemini 嵌入适配器完成真实 API 冒烟验证：文档与问题均返回1024维向量，未下载本地模型。执行方式、实际结果及验证边界见[真实嵌入 API 验证记录](testing.md#gemini-真实嵌入-api-验证2026-12-10)；该结果不代表完整知识库召回已验收。

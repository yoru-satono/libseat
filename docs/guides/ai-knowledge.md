# AI2 规则知识库

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

更新日期：2026-11-27。DeepSeek 或 Gemini 负责对话，本地 Ollama `bge-m3:567m` 负责嵌入，独立 pgvector PostgreSQL 保存知识索引。只需要所选聊天服务商的一个外部 API Key，选择规则见[模型说明](ai-models.md)。切换聊天服务商无需重建嵌入索引。知识库解释操作规则和指标口径；实际预约执行由 [AI3 确认接口](ai-actions.md)完成，运营指标由 [AI4 只读工具](ai-analytics.md)查询在线业务库只读快照，向量检索本身不读写业务数据。

## 本地启动

准备 Docker、Java 25 和 Maven，在仓库根目录执行：

```powershell
./scripts/ai-knowledge.ps1 up
```

命令启动 docker-compose.ai.yml 的两个独立服务，首次拉取约1.2GB模型，再编译并同步知识。模型和索引保存在 Docker 数据卷，后续不会重复下载完整模型。不启动业务后端、不需要 DeepSeek 密钥，也不触碰业务库或分析库。随后按 [AI 助手说明](ai-assistant.md)启动本机后端和前端，访问 /ai。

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

每片正文最多600字符，长段最多100字重叠，嵌入输入附带资料和章节标题。模型标签、Ollama摘要、1024维规格和切分规则组成指纹，改变模型或切分方式必须显式重建：

```powershell
./scripts/ai-knowledge.ps1 rebuild
```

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
| AI_EMBEDDING_MODEL | bge-m3:567m | 更换后执行rebuild |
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

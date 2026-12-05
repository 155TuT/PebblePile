# Android 本地业务接口

首页、对话抽屉和搜索页通过 `PebblePileApplication.coreApi` 访问本地资料库。`LocalCoreApi` 校验输入和修订，`AndroidCoreApi` 接入 Room 和 WorkManager。[CoreApi](../../lib/service/CoreApi.kt) · [业务实现](../../lib/service/LocalCoreApi.kt) · [Android 装配](../../src/runtime/AndroidCoreApi.kt)

## 调用入口

| 操作 | Kotlin 接口 | 数据和结果 |
| --- | --- | --- |
| 发送记录 | `recordTurn` | 传正文、采集方式和 `operationId`。首次发送同时创建对话，以后传回 `conversationId`。回执给出对话、记录及正文来源版本。 |
| 浏览对话 | `queryConversations`、`conversationRecords` | 对话按最近活动时间倒序，成员按采集时间正序。同一时间内按写入顺序排列。 |
| 改对话名 | `renameConversation` | 传对话编号、基准修订和单行名称。人工名称优先，保留原文和回应。 |
| 追加材料 | `recordExperience` | 可指定采集时间。给已有记录追加来源时带上 `recordId` 和 `baseRevision`。 |
| 查记录 | `queryRecords`、`getRecordDetail` | 列表按采集时间倒序，传入的标签须全部命中，排除项退出筛选。详情返回记录、可见来源、任务编号、长期条件和资料库修订。传 `SourceRef` 可只读某一版来源，版本失效时返回 `null`。搜索、人物和事项状态由记录库页面筛选。 |
| 本地数据看板 | `queryNotebookData` | 在一次读取事务中返回按采集时间倒序的可见笔记和来源版本总数。每版原文按所属笔记计一次，跨笔记引证共用该版本。删除笔记、来源或版本后，统计随可见范围更新。 |
| 查条件 | `queryContext` | 按记录编号返回本次条件、长期条件、由修订生成的 `snapshotId` 和资料库修订。 |
| 编辑笔记 | `editRecord` | 同一事务中按 `recordId`、`baseRevision` 和 `operationId` 保存标题与正文。普通笔记标题选填，事项名称必填。正文非空且最多 10,000 个 Unicode 码点。记录编号、采集时间和采集方式保留。仅改标题时沿用当前来源版本，改正文时为主来源写入下一版本。 |
| 修改事项或标签 | `updateRecordTitle`、`updateRecordGoal`、`reviseTag` | 按记录修订更新标题、事项名称和进展，或确认、改名、排除标签、标记待核对。确认可恢复已排除标签。 |
| 核实或新增画像 | `saveProfileTag` | 用记录 ID、当前正文版本、基准修订、操作编号提交判断、维度、条件、方向和原文引句。空 tagId 新增，有 ID 则修改并确认当前来源上的画像；同操作重试返回首次成功回执。 |
| 纠正条件 | `reviseMemory` | `THIS_TIME` 写入当前事项。`FUTURE` 保存为长期条件，校验记录修订和 `basePreferenceRevision`。第一次设置传 0。事务提交后，新条件立即生效。 |
| 记实际反馈 | `recordOutcome`、`getDinnerDecision` | 选择、体验至少填写一项。反馈随原记录保存并获得 `outcomeId`。关联某次建议时，传入该记录下有效的 `decisionId`。按记录和建议编号可找回当时的排序。 |
| 查进展和控制任务 | `getTask`、`controlTask` | 按 `jobId` 读取状态、阶段和等待原因。控制请求带任务自身修订和操作编号，按 `allowedActions` 暂停、继续、取消或重试。 |
| 跟随本地更新 | `observeLibraryChanges`、`observeRecordChanges`、`observeTasks` | 首页和记录库订阅可见记录变化，详情订阅当前记录变化，任务卡片读取指定任务的可见状态。 |

## 写入、回执与重试

### 笔记回应与文档连接器

#### 模型接入

在设置中选择供应商、接口格式和模型。回应模型负责笔记反馈，标题模型读取首条笔记为对话拟名。留空标题模型时沿用回应模型。模型名称可以按账户权限修改。保存有效配置后，新笔记自动请求回应。国内预设使用 API 密钥，自定义 HTTPS 服务可用密钥或匿名接入。移除接入会清除凭据并恢复本地整理。新接入和已有接入共用一套回应材料。每次请求包含本条笔记、用户设置的长期条件，以及本机选出的历史、画像和待核实线索。

| 供应商 | OpenAI 基础地址 | Claude 基础地址 | 接口说明 |
| --- | --- | --- | --- |
| DeepSeek | `https://api.deepseek.com/v1` | `https://api.deepseek.com/anthropic` | [DeepSeek 接口](https://api-docs.deepseek.com/guides/anthropic_api/) |
| 千问 | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `https://dashscope.aliyuncs.com/apps/anthropic` | [百炼基础地址](https://help.aliyun.com/zh/model-studio/base-url) |
| 智谱 | `https://open.bigmodel.cn/api/paas/v4` | `https://open.bigmodel.cn/api/anthropic` | [智谱接入指南](https://github.com/MetaGLM/glm-cookbook/blob/main/vibecoding/glm-4.5-claude-code-integration.md) |
| MiniMax | `https://api.minimax.cn/v1` | `https://api.minimax.cn/anthropic` | [OpenAI 格式](https://platform.minimaxi.com/docs/api-reference/text-openai-api) · [Claude 格式](https://platform.minimaxi.com/docs/api-reference/text-anthropic-api) |

自定义供应商可填写 HTTPS 基础地址或完整接口地址。OpenAI 格式使用 Chat Completions，系统提示和笔记分别放入 system、user 消息。Claude 格式使用 Messages，系统提示放在顶层 `system`，笔记放入 user 消息，并设置 `max_tokens`。回应只取可见文本。两种格式共用引文、来源版本和候选标签的校验逻辑。

#### 回应模型怎样读取附件

发送前，应用核对整批附件的格式、顺序和本机可读性。回应请求附上本条的原件或原文，模型根据正文的问题作答。只有附件时，模型可以简述材料要点。画像判断仍须引用用户亲自写下的正文或历史笔记。命名模型仅读取用来拟名的正文。

| 接入 | 附件进入回应的方式 |
| --- | --- |
| DeepSeek · `deepseek-flash` | 上传到 Files API。PDF、Word、PowerPoint 使用图文解析，图片、文本、表格和电子书使用 `user_data`。OpenAI 消息引用 `file_id`，Claude 消息用 `image` 或 `document` 引用同一文件。[文件接口](https://api-docs.deepseek.com/guides/files_api/) · [文档解析](https://api-docs.deepseek.com/guides/document_parsing/) |
| 千问 | OpenAI 格式的 `qwen-long` 用 `file-extract` 上传 DOCX、PDF、XLSX、文本、电子书和支持的图片，按选择顺序在第二条系统消息中引用文件。百炼仍在解析时，客户端等待后复用同一组文件编号。其他视觉模型可通过图片内容块读取原图。[Qwen-Long](https://help.aliyun.com/zh/model-studio/long-context-qwen-long) · [视觉理解](https://help.aliyun.com/zh/model-studio/vision) |
| 智谱 | 支持视觉输入的模型读取图片。OpenAI 格式通过 `image_url` 传原图的 Base64，Claude 格式使用 `image` 块。glm-4.7 读取纯文本，图片可选 glm-4.6v 等视觉模型。[GLM 视觉模型](https://docs.bigmodel.cn/cn/guide/models/vlm/glm-4.6v) |
| MiniMax | 多模态模型通过 OpenAI 或 Claude 格式读取 JPEG、PNG、GIF、WebP 及 MP4、AVI、MOV、MKV。UTF-8 文档用文本块传入。[OpenAI 格式](https://platform.minimax.cn/docs/api-reference/text-openai-api) · [Claude 格式](https://platform.minimax.cn/docs/api-reference/text-anthropic-api) |
| 自定义 HTTPS | OpenAI 格式用 `image_url` 传图片，用 `file.file_data` 传 PDF。Claude 格式用 `image`、`document` 传 Base64 原件。两者均可直接传 UTF-8 文本，实际支持情况由所选端点和模型决定。[Chat Completions 文件输入](https://developers.openai.com/api/docs/guides/file-inputs) · [Claude PDF](https://platform.claude.com/docs/en/build-with-claude/pdf-support) |

临时上传与回应使用同一供应商的 HTTPS 主机。应用在请求结束后逐份删除已上传的文件，删除失败时再试一次。DeepSeek 同时设置一小时到期。两次清理均失败时，记录会提示用户到供应商文件列表核对，并保留本机原件供重试。格式、大小或模型权限不符时，当前记录显示原因。开发包的 Codex 配对通道处理纯文本，带附件的记录可切换到 API 接入后重试。

#### 笔记与导出

带附件的新笔记和正文编辑在提交时读取已启用的模型配置版本，将它与该次回应处理一起持久化。自动唤醒和进程重启只能继续发送给这次选定的接入。用户关闭接入后转为仅本机；排队期间更换接入会提示确认。用户从原记录点重试，才会采用此时选中的模型重新读取附件。

`recordTurn(text, captureMethod, operationId, conversationId, attachments)` 接收当前草稿按选择顺序保存的附件清单，每项含 `id`、`name`、`mimeType` 与 `sizeBytes`。正文和附件至少有一项，正文最多 10,000 个码点。附件须已完成本机导入，归属随记录在同一事务提交。相同操作 ID 和输入返回首次回执，替换或调整附件顺序须使用新的操作 ID。纯文字调用沿用原签名。

记录通过 `noteAttachments` 读取有序清单。只有附件的记录保存空正文。回应模型接收 `complete(context, attachments)`，其中附件限于本条已保存的记录。启用接入时请求可读回应，未配置时记为仅本机。格式或接入不支持时保留笔记，回应进入失败状态，可更换模型并从本条重试。回应另存本次附件编号，文件内文字和模型解读不会写回本人原话；标签引文须能定位到用户输入的正文。

编辑可给纯附件笔记补正文，也可清空带附件笔记的正文。正文变更后保留文件，按新来源版本重新回应。提交结果前复核当前正文、附件顺序、发送时选定的接入、历史依据和连接版本。删除后本机停止后续取件与结果写入，已经发给第三方服务的内容按该供应商的数据条款处理。命名请求只接收首条有正文笔记的文字，纯附件笔记使用本地文件名作为初始对话名。

首页先保存原话，后台按正文版本处理。接入模型时先请求回应，再整理记忆。本机模式直接整理。`responseStage` 区分等待、发送中、收到回应、仅本机和失败。`memoryStage` 区分等待、处理中、已写入和失败。用户可在记录下通过 `requestNoteReply(recordId)` 重试。重启后从已提交的阶段继续。

写日记与提出问题都使用 `recordTurn`。回应通过同一个 `recordId` 关联原文，重试沿用该编号。跨记录解释写入 `RecordTag.profile`，引用当轮的 `sourceRef`，并为较早的本人引文另存来源版本。回应请求用 `profile` 传递可复用画像，用 `tentative` 单列有两处引文支撑的近期解释。断开某条记录与旧来源的引用后，重试该条回应时也会排除这一来源版本。[成对引证和状态流转](../algorithm/cross-record-inference.md)

回应引用当时的正文、长期条件及实际依赖的历史来源版本。本机按首次写入顺序从本轮以前的可见本人笔记中选择历史。每次发布前在写事务内重算该输入，复核模型配置、来源和条件，过期结果进入可重试状态。离线模式和模型请求失败都可从本条生成本地候选。对话命名独立接收首条笔记，用户改过的名称始终保留。

`exportNotesMarkdown(recordId)` 读取单条笔记的当前原文、采集时间与标题。省略编号时读取全部可见笔记，按采集时间从早到晚排列，时间相同时保持写入顺序。保留 Markdown 原文的空行、缩进和行末空格。导出使用系统选择的文件位置，确认保存时重新读取；所选笔记已移除或资料库为空时返回 `null`。

设置中的 `exportMemoryMarkdown()` 按当前可见资料生成个人建模文档。用户先预览，再选择保存位置。其他 Agent 可根据引文核对用户设置的长期条件、已确认的标签和待核对的线索。

回应模型读取本条完整笔记，保存上限为 10,000 码点。命名模型仅读取首条笔记，超过 4,096 码点时取前 3,072 和后 1,000 码点。历史仅从本库中当时已写入的本人笔记选择，排除来自系统分享的其他笔记。一次回复若在发送期间遇到历史编辑、画像更正或配置变更，提交阶段核对失败，用户可按新材料重试。

文件还列出最近 12 条笔记的摘录与各主题涉及的记录数。每条引文注明记录编号、来源编号和版本。再次导出时使用最新资料，已保存的文件由用户管理。模型接口使用 HTTPS，密钥经 Android Keystore 加密后保存在应用私有目录。

每份仓储绑定一个资料库。`CoreRepository.read` 提供一致的读视图，`write` 在一个事务内检查请求、更新数据、递增资料库修订并保存回执。首次保存一起写入记录、来源和适用的整理任务。提交成功后才通知调度器。[仓储契约](../../lib/repository/CoreRepository.kt) · [SQLite 存储](android-storage.md)

| 字段 | 何时使用 |
| --- | --- |
| `operationId` | 客户端为一次写操作生成。库内用 `(clientId, operationId)` 唯一定位回执。摘要包括接口版本、方法和参数。原样重发返回第一次的回执和提交修订。同键更换参数返回 `INVALID_INPUT`，原因是 `OPERATION_ID_REUSED`。 |
| `revision`、`baseRevision` | 记录回执中的 `revision` 是对象修订，修改时作为 `baseRevision` 提交。任务控制使用任务修订，跨对象删除使用预览时的资料库修订。 |
| `libraryRevision` | 标识整份资料库在读出或提交时的修订，便于比较两次操作的先后。 |
| `source.sourceId`、`source.sourceVersion` | 指向本次材料的具体版本。记录的标题、状态等可以继续修改，引文仍按原来的来源版本定位。 |

发生 `REVISION_CONFLICT` 时，调用方保留草稿，展示最新记录、任务或长期条件。用户核对后用新操作编号和当前修订提交。仓储写入失败时整笔回滚，回执为 `PROCESSING_FAILED` 且 `retryable=true`，可以原样重试。

## 建议、依据与反馈

一条晚餐建议有自己的 `decisionId`。排序结果保留提问条件、算法版本、候选顺序和依据，`rankingBasis` 记录采用的偏好、范围未命中的偏好和筛掉的菜品。每条引文通过记录、来源版本及 Unicode 码点半开区间 `[start,end)` 查回原话。例如「🍜热汤面」里的「热汤面」位于 `[1,4)`，Kotlin 取子串前用 `offsetByCodePoints` 换成 UTF-16 下标 `[2,5)`。[晚餐排序与来源](../algorithm/dinner-ranking.md)

详情用反馈保存的 `decisionId` 对照当时的推荐和实际吃的菜。单独记录体验时可省略编号。反馈、纠正条件都在提交事务中完成。修改本次条件或长期偏好后，详情收起已失效的建议，新提问按新条件排序。仍有效的历史依据可以回查。删除来源或解除相关引用时，受影响的建议撤回，反馈保留原建议编号。[记录与回查](../frontend/android-record-flow.md)

## 删除契约

在抽屉长按对话，预览影响后确认删除。`CONVERSATION` 的范围包含容器、成员记录和各自拥有的来源。预览和确认之间资料发生变化时，用户按新范围确认。`RECORD` 和 `SOURCE` 仍可单独删除。解除跨记录引用时，原记录保留自己的材料。[数据库设计](database-design.md#64-纠正停用与删除)

| 入口 | 请求和结果 |
| --- | --- |
| `previewDeleteMemory(target)` | 读取目标及依赖，返回 `previewId`、`baseRevision` 和 `impact`。影响清单按移除、失效、取消、重算给出去重计数，并列出受影响的记录编号。 |
| `deleteMemory(request)` | 提交目标、预览标识、预览时的资料库修订和操作编号。事务内重查授权和影响清单，预览失效时返回 `REVISION_CONFLICT` 和 `preview_again`。成功回执含删除范围、清理状态及适用的 `jobId`。进程重启后重新预览待确认的删除，已成功提交的请求仍可原样重放。 |
| `removeSourceReference` | 提交引用方的记录编号、记录修订、精确来源版本和操作编号。撤回依赖这处引用的内容，来源及其他独立引用继续保留。 |

删除记录会隔离其拥有的各版来源，保留引用自其他记录的原材料。删除单个来源会撤回各记录对其各版原话的引用，原记录仍可保留其他材料。核心区分整对象删除（`FULL_OBJECT`）与引用变化（`RECORD_VIEW`），以免沿一条跨记录引用误删另一条记录的原话。[删除依赖接口](../../lib/repository/DeletionRepository.kt)

预览也追踪整理过程中的输入。其他记录的检查点使用了待删材料时，对应阶段及后续阶段计入 `invalidate.task_result`，所属记录列入 `affectedRecordIds`。长期条件来自待删记录时，清单列出 `invalidate.future_condition`。确认删除沿用这份依赖计划。[检查点依赖](../../src/storage/DietCheckpointInvalidation.kt) · [设备删除回归](../../test/device/db/RoomDeletionReviewTest.kt)

确认后，Room 在同一事务写入隔离标记、回执和清理任务，取消依赖任务并撤回受影响的标签和建议。旧回执保留原提交修订，清除已删内容的标题和来源引用。Worker 按 `isolated` → `sources_removed` → `records_removed` → `complete` 推进，依次清除计划中的来源版本、记录和旧任务输入。每一步连同检查点提交。失败时从上次成功的检查点重试，隔离期间数据持续退出查询。清理任务由系统推进，调用方凭原 `jobId` 查询最新进度。[Room 隔离处理](../../src/storage/RoomDeletionWriter.kt) · [清理执行器](../../src/storage/RoomCleanupRunner.kt)

## 契约验证

[六步回执样例](core-api-receipt-examples.json)使用旧版 `recordExperience` 来源接口，覆盖保存、改名、重发、冲突和按版本回查。样例从空库开始，整理任务在测试中保持排队。`expectedResponse.revision` 对应资料库修订 `libraryRevision`，`data.recordRevision` 对应记录修订 `revision`。执行时按首次回执绑定实际编号。[共享契约用例](../../test/shared/service/CoreApiContractSuite.kt)

事务回归还覆盖并发重发、写入中断回滚以及数据库重开后读取原回执。删除回归分别检查预览失效、跨记录引用、旧任务输入和保留材料。[Room 事务测试](../../test/unit/db/RoomCoreContractTest.kt) · [设备删除回归](../../test/device/db/RoomDeletionReviewTest.kt) · [测试与验收](../../test/README.md)

# Android 本地业务接口

首页、记录库、详情和系统分享通过 `PebblePileApplication.coreApi` 访问同一份本地资料库。页面调用 Kotlin 接口，`LocalCoreApi` 负责输入校验、修订冲突和回执。`AndroidCoreApi` 接入 Room 和后台任务。保存原话后即可打开详情，整理和发布建议可稍后完成。[CoreApi](../../lib/service/CoreApi.kt) · [业务实现](../../lib/service/LocalCoreApi.kt) · [Android 装配](../../src/runtime/AndroidCoreApi.kt)

## 调用入口

| 操作 | Kotlin 接口 | 数据和结果 |
| --- | --- | --- |
| 保存原话 | `recordExperience` | 提交正文、采集方式和 `operationId`，可指定采集时间。新记录省略基准修订，追加材料带原 `recordId` 和 `baseRevision`。回执给出记录编号、记录修订、精确来源版本及适用的任务编号。 |
| 查记录 | `queryRecords`、`getRecordDetail` | 列表按采集时间倒序，传入的标签须全部命中，排除项退出筛选。详情返回记录、可见来源、任务编号、长期条件和资料库修订。传 `SourceRef` 可只读某一版来源，版本失效时返回 `null`。搜索、人物和事项状态由记录库页面筛选。 |
| 查条件 | `queryContext` | 按记录编号返回本次条件、长期条件、由修订生成的 `snapshotId` 和资料库修订。 |
| 编辑笔记 | `editRecord` | 同一事务中按 `recordId`、`baseRevision` 和 `operationId` 保存标题与正文。普通笔记标题选填，事项名称必填。正文非空且最多 10,000 个 Unicode 码点。记录编号、采集时间和采集方式保留。仅改标题时沿用当前来源版本，改正文时为主来源写入下一版本。 |
| 修改事项或标签 | `updateRecordTitle`、`updateRecordGoal`、`reviseTag` | 按记录修订更新标题、事项名称和进展，或确认、改名、排除标签、标记待核对。确认可恢复已排除标签。 |
| 纠正条件 | `reviseMemory` | `THIS_TIME` 写入当前事项。`FUTURE` 保存为长期条件，校验记录修订和 `basePreferenceRevision`。第一次设置传 0。事务提交后，新条件立即生效。 |
| 记实际反馈 | `recordOutcome`、`getDinnerDecision` | 选择、体验至少填写一项。反馈随原记录保存并获得 `outcomeId`。关联某次建议时，传入该记录下有效的 `decisionId`。按记录和建议编号可找回当时的排序。 |
| 查进展和控制任务 | `getTask`、`controlTask` | 按 `jobId` 读取状态、阶段和等待原因。控制请求带任务自身修订和操作编号，按 `allowedActions` 暂停、继续、取消或重试。 |
| 跟随本地更新 | `observeLibraryChanges`、`observeRecordChanges`、`observeTasks` | 首页和记录库订阅可见记录变化，详情订阅当前记录变化，任务卡片读取指定任务的可见状态。 |

## 写入、回执与重试

### 笔记回应与文档连接器

首页先保存原话，再为这条笔记显示本地提要。用户启用 API 接入后，`requestNoteReply(recordId)` 可以向指定模型请求回应。请求携带当前正文和用户设为长期有效的条件。模型端口接收系统提示与有长度上限的材料，返回回应和带引文的候选标签。请求期间更换服务或模型、撤销授权，都会让在途的结果作废。已保存的回应保留当时使用的模型名。网络失败时原笔记和本地提要仍可阅读，用户可以重试。

回应单独保存，引用正文的来源版本及长期条件的修订。修改正文或删除来源会撤回旧回应。改名保留回应。用户在设置里预览 `exportMemoryMarkdown()` 生成的文档，再选择保存位置。其他 Agent 可读取这份 Markdown，区分用户设置的长期条件、确认过的标签和算法整理的线索。导出时读取同一份可见资料快照，文件内容以预览时为准。

文件还列出最近 12 条笔记的原文摘录，并按主题统计涉及多少条记录。每条引文注明记录编号、来源编号和版本。重新导出会采用用户最新的编辑和删除结果，已保存的文件由用户管理。模型接口地址使用 HTTPS，密钥经 Android Keystore 加密后保存在应用私有目录。停用 API 后，后续输入继续使用本地提要。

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

在笔记详情中，用户先预览整条记录的删除影响，再确认移除。预览过期后，页面重新展示当前影响，等待再次确认。核心还支持按来源删除以及解除跨记录引用。解除引用时，来源所属的原记录仍保留，引用方的读视图及受影响的标签、建议随之更新。Room 以当前设备上的资料库所有者执行这些操作。接口中的独立认识实体 `KNOWLEDGE_ITEM` 见[数据库设计](database-design.md#64-纠正停用与删除)。

| 入口 | 请求和结果 |
| --- | --- |
| `previewDeleteMemory(target)` | 读取目标及依赖，返回 `previewId`、`baseRevision` 和 `impact`。影响清单按移除、失效、取消、重算给出去重计数，并列出受影响的记录编号。 |
| `deleteMemory(request)` | 提交目标、预览标识、预览时的资料库修订和操作编号。事务内重查授权和影响清单，预览失效时返回 `REVISION_CONFLICT` 和 `preview_again`。成功回执含删除范围、清理状态及适用的 `jobId`。进程重启后重新预览待确认的删除，已成功提交的请求仍可原样重放。 |
| `removeSourceReference` | 提交引用方的记录编号、记录修订、精确来源版本和操作编号。撤回依赖这处引用的内容，来源及其他独立引用继续保留。 |

删除记录会隔离其拥有的各版来源，保留引用自其他记录的原材料。删除单个来源会撤回各记录对其各版原话的引用，原记录仍可保留其他材料。核心区分整对象删除（`FULL_OBJECT`）与引用变化（`RECORD_VIEW`），以免沿一条跨记录引用误删另一条记录的原话。[删除依赖接口](../../lib/repository/DeletionRepository.kt)

预览也追踪整理过程中的输入。其他记录的检查点使用了待删材料时，对应阶段及后续阶段计入 `invalidate.task_result`，所属记录列入 `affectedRecordIds`。长期条件来自待删记录时，清单列出 `invalidate.future_condition`。确认删除沿用这份依赖计划。[检查点依赖](../../src/storage/DietCheckpointInvalidation.kt) · [设备删除回归](../../test/device/db/RoomDeletionReviewTest.kt)

确认后，Room 在同一事务写入隔离标记、回执和清理任务，取消依赖任务并撤回受影响的标签和建议。旧回执保留原提交修订，清除已删内容的标题和来源引用。Worker 按 `isolated` → `sources_removed` → `records_removed` → `complete` 推进，依次清除计划中的来源版本、记录和旧任务输入。每一步连同检查点提交。失败时从上次成功的检查点重试，隔离期间数据持续退出查询。清理任务由系统推进，调用方凭原 `jobId` 查询最新进度。[Room 隔离处理](../../src/storage/RoomDeletionWriter.kt) · [清理执行器](../../src/storage/RoomCleanupRunner.kt)

## 契约验证

[六步回执样例](core-api-receipt-examples.json)从开启自动整理的空库开始，让整理任务保持排队，依次保存原话、改名、原样重发、更换载荷重发、按旧修订纠正和按版本回查。JSON 中的 `expectedResponse.revision` 对应 Kotlin 的 `libraryRevision`，`data.recordRevision` 对应记录回执的 `revision`。样例使用固定编号，执行时按首次回执绑定实际生成的标识。[共享契约用例](../../test/shared/service/CoreApiContractSuite.kt)

事务回归还覆盖并发重发、写入中断回滚以及数据库重开后读取原回执。删除回归分别检查预览失效、跨记录引用、旧任务输入和保留材料。[Room 事务测试](../../test/unit/db/RoomCoreContractTest.kt) · [设备删除回归](../../test/device/db/RoomDeletionReviewTest.kt) · [测试与验收](../../test/README.md)

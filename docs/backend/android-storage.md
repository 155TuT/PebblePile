# Android 本地存储

首页和系统分享的原话保存在本机的 `pebblepile.sqlite`，当前数据库版本为 8。`conversationId` 定位对话，`recordId` 定位其中一条记录，来源编号和版本定位当时的原文。[数据库设计](database-design.md) · [业务接口](core-api-contract.md)

## 一条记录怎样落库

首次发送在一个 Room 事务内写入对话、成员关系、记录、来源和操作回执。续写会新增成员并更新对话的活动时间。每条记录各自保存回应与记忆的阶段。WorkManager 按记录和来源版本唤醒处理，启动恢复会补上提交后尚待派发的工作。

编辑正文会写入同一来源的下一版本，列表读当前正文，历史证据按原来的版本回查。只改标题会更新记录修订。删除确认在事务中写入隔离标记，记录随即退出查询；后台任务再按清理计划移除数据。[编辑与删除契约](core-api-contract.md)

| 表 | 保存的内容 |
| --- | --- |
| `conversations`、`conversation_turns` | 对话名称、名称来源、最近活动时间和修订。每条记录归属一个对话，成员关系同时引用对话和记录。 |
| `note_responses` | 模型、系统提示版本、回应、候选标签、正文版本和长期条件来源。发布回应与记忆递增资料库修订，编辑正文单独校验记录修订。 |
| `libraries` | 资料库修订和以后生效的偏好条件。 |
| `records`、`source_versions` | 记录及其每一版来源。场景决定保存当次候选、证据、参与计算的来源版本和条件所属记录。引文按来源 ID、版本和原文区间回查。 |
| `organized_sources` | 允许后台场景任务处理的确切来源版本。 |
| `tasks`、`scheduler_jobs`、`task_checkpoints` | 业务任务、含各阶段产物和租约的调度快照，以及每个任务最近一次提交的检查点。 |
| `dinner_publication_counts` | 每条记录发布晚餐决定的次数，用于区分发布结果和修改算法输入引起的修订变化。 |
| `operation_receipts` | 以客户端 ID 和操作 ID 为主键，保存请求摘要、首次成功的回执和删除范围。 |
| `deletion_markers`、`deletion_jobs` | 已隔离的对象和后台清理计划。删除确认后，查询即按隔离标记决定可见范围。 |

相同操作重发时返回原回执。沿用操作 ID 更改内容时，错误码为 `INVALID_INPUT`，原因为 `OPERATION_ID_REUSED`，提交依赖的修订已变化时会收到 `REVISION_CONFLICT`。文件库启用 WAL、`synchronous=FULL` 和外键约束。[Room 实体](../../src/storage/DatabaseEntities.kt) · [仓储读写](../../src/storage/RoomCoreRepository.kt)

## 已安装版本怎样升级

早期版本把资料保存在 SharedPreferences。首次访问仓储时，应用在一个事务中导入记录、来源版本、任务、回执、偏好和资料库修订，提交后清理旧数据。两处都有数据时，应用先核对原快照。数据冲突或旧资料解析失败时保留原件，供后续重试。[旧资料导入](../../src/storage/RoomStore.kt)

| 数据库版本 | 迁移内容 |
| --- | --- |
| 1 → 2 | 改用复合操作键及清理任务主键。相同操作留下最后一次存储的回执。 |
| 2 → 3 | 新增调度快照表，为输入键建立唯一索引。 |
| 3 → 4 | 根据成功创建整理任务的历史回执，补登记允许整理的来源版本。 |
| 4 → 5 | 新增晚餐决定发布计数。对已完成排序、记录修订仍匹配且记录仍可见的旧版晚餐任务，沿用原任务 ID 和检查点，重新排队发布决定。 |
| 5 → 6 | 根据成功修改事项的历史回执，为相应记录回填 `goalEnabled`。已设为事项、进展仍为「待开始」的记录继续显示事项，普通笔记继续按正文展示。 |
| 6 → 7 | 增加笔记回应表，回应引用正文版本。 |
| 7 → 8 | 把每条可见的旧记录放进独立对话，保留记录编号、名称、各版来源、已有回应和人工标签。用户打开对话即可继续写。 |

版本 6 也会将旧版仍可操作的 `APPLY_FEEDBACK` 和 `REBUILD_CONTEXT` 任务标为 `CANCELLED`。历史任务编号和回执可继续查询，已经保存的反馈和条件仍然有效。新版直接在提交反馈或修改条件的事务中保存结果。

升级时，应用从保留的排序检查点补回旧决定使用的来源版本和条件。检查点已经清理的旧决定，只能按留存的引文追溯。新版在发布决定时一并保存这些依赖，以后删除来源或条件时，即使检查点已经清理，也能找到受影响的决定。

文件库配置与各版 SQL 见[数据库定义](../../src/storage/PebbleDatabase.kt)。

## 存储回归

在仓库根目录运行 JVM 测试，连接模拟器或真机后运行设备测试。

```powershell
python scripts/gradle.py :app:testDebugUnitTest --tests "*RoomCoreContractTest"
python scripts/gradle.py :app:connectedDebugAndroidTest
```

`RoomCoreContractTest` 检查并发重发、事务回滚、来源版本、时间线顺序和文件重开。`RoomStorageContractTest` 在设备上检查旧资料导入、迁移失败后的原件，以及文件库的 WAL、同步级别和外键约束。

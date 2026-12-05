# Android 回归测试

[当前互动画像 benchmark](interactive_profile_benchmark/README.md)固定为 `interactive-profile-4`，对照八位人物换场景前后的选择、依据与认识的写入。仓库根目录运行 `python -B test/interactive_profile_benchmark` 校验版本与结果，加 `replay` 可离线重建 40 份请求及写入回执。[跨轮提交与删除测试](unit/db/ProfileTurnContractTest.kt) · [设备核实流程](device/ProfileReviewFlowTest.kt)

早期研究另有 Python 标准库的[配对回放](memory_benchmark/README.md)，保留全量原文与紧凑上下文的历史比较。

从欢迎页连续写两条笔记，再建一段对话。核对侧栏里有两个名称，搜索能定位到具体原话，改名与删除作用于所选对话。草稿恢复、Markdown 原地编辑、回应与记忆的状态见[设备复验](../docs/frontend/android-record-flow.md#在设备上复验)。

晚餐样例单独验证推荐、纠正与反馈。按 `recordId` 找回记录，按 `sourceId` 和来源版本找回引文，再按 `decisionId` 核对反馈对应的建议。[逐字输入与预期](fixtures/issue10/README.md) · [业务接口与回执](../docs/backend/core-api-contract.md)

## 运行测试

在仓库根目录执行。前三条命令校验晚餐样例、发布规则和 JVM 用例。最后一条在已连接的测试机或模拟器上运行。

```powershell
python test/fixtures/issue10/check_fixtures.py
python -m unittest discover -s test/release -p test_android_promotion.py
python scripts/gradle.py :scheduler-core:test :scheduler-android:testDebugUnitTest :app:testDebugUnitTest
python scripts/gradle.py :app:connectedDebugAndroidTest
```

[unit/](unit/) 存放应用单元测试，[device/](device/) 存放设备用例，[shared/](shared/) 提供两者共用的契约和样例读取方式。调度状态机和 Android 唤醒策略分别在 [scheduler-core/](scheduler-core/) 和 [scheduler-android/](scheduler-android/) 验证。运行 `python scripts/gradle.py :scheduler-core:test :scheduler-android:testDebugUnitTest :scheduler-android:assembleDebug` 可单独检查这两个模块。

| 层次 | 主要用例 | 核对内容 |
| --- | --- | --- |
| 业务与存储 | [共享契约](shared/service/CoreApiContractSuite.kt)、[对话与记录迁移](unit/db/ConversationTest.kt)、[笔记与事项迁移](unit/db/RoomNotebookTest.kt)、[Room 事务](unit/db/RoomCoreContractTest.kt)、[设备存储](device/db/RoomStorageContractTest.kt) | 首次写入、编辑后的来源版本、5 → 6 和 7 → 8 升级、整段删除与隔离、重发、修订冲突、事务回滚与冷启动读取 |
| 算法 | [笔记主题与人物](unit/algorithm/CaptureMetadataTest.kt)、[饮食回放](unit/algorithm/AlgorithmBaselineTest.kt) | 关键词与实际引文、人物提及与邮箱的区分，以及场景证据、条件和排序 |
| 任务 | [调度测试](scheduler-core/SchedulerSelfTest.kt)、[Room 检查点](device/db/RoomTaskStoreTest.kt)、[WorkManager 集成](device/db/WorkDispatchIntegrationTest.kt) | 任务中断后从检查点恢复，同一阶段只提交一次，重复唤醒保留原决定 |
| 页面 | [日期树与长按菜单](device/RecordDrawerTest.kt)、[记录与分享](device/RecordFlowTest.kt)、[Markdown 排版](unit/NoteMarkdownTest.kt)、[编辑与删除](device/NotebookEditingFlowTest.kt)、[失败恢复](device/PageRecoveryTest.kt)、[建议与反馈](device/DinnerDetailIntegrationTest.kt) | 冷启动、侧栏宽度、会话改名、搜索定位、原位编辑、删除预览和旧预览复查，以及给原决定补记反馈 |
| 外观与首次使用 | [设置行与字号适配](device/AppearanceModeTest.kt)、[欢迎与配置](device/WelcomeFlowTest.kt) | 核对图标、标题与右侧控件的位置，切换主题并重开。逐页选择或跳过用途与模型，点推荐卡填入草稿再发送。 |
| 笔记原文 | [Markdown 文件导出](device/NoteExportFlowTest.kt) | 从本地数据保存一条或整本笔记。核对原文、空行、记录顺序和取消保存后的状态。 |
| 模型与连接器 | [笔记上下文](unit/algorithm/NotebookContextTest.kt)、[回应与来源](unit/db/NoteResponderTest.kt)、[密钥与服务地址](device/ModelConnectionDeviceTest.kt)、[设置与文档导出](device/ConnectionSettingsFlowTest.kt) | 用测试模型检查提示词、材料预算、来源修订和授权变更。用设备密钥库保存接入设置，核对导出文件与预览的内容 |

Android CI 按提交保存 JVM 测试报告。发布工作流在 API 35 模拟器上运行调试版本的设备测试，再安装签名候选 APK，检查应用能否启动并保持运行。真机操作记录需注明所测 APK 的 SHA-256、机型、系统版本和操作结果。[Android CI](../.github/workflows/android-ci.yml) · [候选包检查脚本](release/android-candidate-smoke.sh)

## 12 月 5 日互动画像复验

固定第四版后，另用 Android 16 开发包和已登录的本机 Codex 跑通三轮首页点击。两份原话生成的判断保持待核实，第三轮桥端记录了两条历史及一条待核实认识。此次验证还修复了记录已保存后偶发的界面误报。[配对、截图、实际输入输出与最终包摘要](../docs/engineering/codex-android-debug.md#2026-12-05-模拟器实测)

第四版通过 159 项应用 JVM 测试及 21 项调度测试。新增覆盖完整分句、主语承接、重复来源、混入无效引文及删除历史来源后的回查。Android 16（API 36）另外通过首页核实、Room 重开后核实与改写、旧新版 JSON 回读 3 项设备用例。模拟器内安装包与本地最终 APK 的 SHA-256 一致，均为 `992edad6cd3d61f132c3401814780e3361075ce4049a46028d9725310013f711`。[跨记录与来源失效测试](unit/db/ProfileTurnContractTest.kt) · [第二批留出集与预注册](interactive_profile_benchmark/v3/followup/preregistration.json)

第三版跨记录推断通过 155 项应用 JVM 测试及 21 项调度测试。另在 Android 16 模拟器上通过 3 项设备用例，核对两处引文的查看、Room 重开后的确认与人工改写、旧 JSON 与新 JSON 回读。第三版调试 APK 的 SHA-256 为 `7101b5bf1e4002d52ad8f4c5181c92a39897ca3f4fce8e7ce5dccd49c1120636`。[首批新人物对照](interactive_profile_benchmark/v3/report.md)

此前第二版通过 Android 应用 147 项 JVM 测试、调度核心 19 项和 Android 调度 2 项。Android 16 模拟器另外通过[画像核实设备用例](device/ProfileReviewFlowTest.kt)，覆盖从首页发送，到确认、改条件、排除、恢复、自定义和从设置回查来源。该版调试包 SHA-256 为 `80d66913353013404446c4399e5b77664425379c718b3c98156f68c564417cf6`。

独立模型实验使用虚构人物和生产 Kotlin 上下文。第二版 100 份实际请求和各轮写入回执经离线重建逐项匹配。设备用例验证操作；模型用量、画像分与事实题分数见[五组报告](interactive_profile_benchmark/v2/report.md)，人工核实对下一轮建议的作用见[配对实验](interactive_profile_benchmark/review-feedback/report.md)。

### 首页与附件

Android 设备从系统文件选择器同时加入图片和文档，移除一份后关闭应用。再次打开草稿，核对正文、附件顺序和图片预览，再发送纯附件笔记。PDF 与 DOCX 按各自 MIME 交给系统，接收方能读取原始字节。触屏、硬件 Tab、五行滚动和小屏键盘各自覆盖。[附件设备用例](device/NoteAttachmentFlowTest.kt) · [输入交互用例](device/FrontendFlowTest.kt)

模型协议测试用合成文件核对 HTTPS 请求中的原件、文件编号、顺序和清理。事务用例覆盖离线保存、更换供应商后重试，以及上传中删除笔记。[模型附件协议](unit/algorithm/ModelAttachmentTransportTest.kt) · [附件事务](unit/db/NoteAttachmentContractTest.kt)

2026-12-05 的回归通过了 194 项 JVM 用例。Android 16 模拟器通过 121 项设备用例，另 1 项需要电脑端 Codex 配对，本轮跳过。独立 APK 与 Expo 开发包均已构建，debug、release Lint 错误数均为 0。供应商请求由模拟 HTTPS 服务接收，逐字节核对上传文件。

### 附件改动后的封存复核

在仓库根目录运行 `python -B test/interactive_profile_benchmark/v3/followup/replay_frozen.py`，从封存的 v2、v4 二进制重新生成 40 份请求和写入回执。本轮离线回放全部相符。另用当前 App 的 debug 类替代封存 v4 类，在临时目录编译同一驱动，逐轮核对了同样的 40 份文本请求与写入回执。

默认命令 `python -B test/interactive_profile_benchmark` 同时核对当时的生产源码指纹，当前会报告 `Frozen file changed: lib/model/Models.kt`。六个受检文件中，`Models.kt` 增加了记录及回应的附件字段，`NoteResponder.kt` 增加当条附件的权限复核、模型调用和结果写入。三个算法文件和 `NoteHttpClient.kt` 的封存指纹相符。

## 12 月 4 日对话与记录复验

在 Android 16 模拟器上将屏宽设为 360 dp，开启飞行模式。冷启动和从桌面重开都进入欢迎页。连续写下两条笔记后，再建一段对话。侧栏宽 270 dp，按对话列出两个名称。改名后仍能用原词找到第一条笔记，在首页就地修改 Markdown。删除预览列出同段的两条记录和三个来源版本。取消后仍可编辑，确认并重开后可以继续读写另一段对话。

设置行的图标左边距和图文间距均为 16 dp。滑杆在字号文字右侧，GitHub 地址和各项许可可以直接阅读。HTTPS 适配器使用模拟连接分别核对回应与命名请求，Room 回归覆盖回应落盘后恢复记忆处理、手工改名优先和旧笔记升级。[对话与迁移](unit/db/ConversationTest.kt) · [设置与连接器](device/ConnectionSettingsFlowTest.kt)

独立 Android 工程与 Expo 宿主均已构建。最终调试包通过 153 项 JVM 测试和 109 项设备测试，全部执行。应用 Lint 为 0 错误、8 项警告，调度模块通过 Lint。独立调试 APK 的 SHA-256 为 `64bfa8291cc465e8f9634c0b7d6773cdc546136ee01d41d73dfa7a75fbe21aa3`。

## 12 月 2 日开发版记录流与连接器复验

2026 年 12 月 2 日，在 360 dp 宽的 Android 16 模拟器上开启飞行模式。从首页写下草稿，强制停止并重开应用后，发送恢复的原文，再从系统分享补入两条中文记录。侧栏按日期列出三条原文，长按其中一条改名后，可以用新名称独立搜索。取消删除后原文可读，确认并重开后搜索结果随之更新。

在连接器预览中核对笔记摘录，使用 Android 系统文件选择器存入下载目录。从设备取回文件后，可以按记录编号和来源版本找到原文。模型接入使用模拟服务验证消息、凭据和回应，设备测试另行检查密钥存储及更换服务地址时的处理。[模型与导出契约](../docs/backend/core-api-contract.md#笔记回应与文档连接器)

独立 Android 工程与 Expo 宿主均已构建。144 项 JVM 测试、105 项设备测试全部通过。独立调试 APK 的 SHA-256 为 `24432bdf70bd65e444eef9cd4f499171a7f1b4307a38d7bc5860eec90dffc5c0`。

## 上一版记事本设备复验

2026 年 12 月 2 日，在 Android 16（API 36）模拟器上开启飞行模式，以 360 dp 屏宽写下一条还书笔记。强制停止再打开，草稿仍在。把还书日期从周四改为周五后，再次启动应用，能按新日期找回原笔记。取消删除后原文可读，确认删除并再次启动后，记录库和搜索均已移除这条笔记。

该版本通过 134 项 JVM 测试和 99 项设备测试。设备复验使用的独立调试 APK 的 SHA-256 为 `a0a67a2082e69727901cc2a3177b5e7da7da02b3bb1f191f3e61217f6a1d67e5`。

## 根目录迁移验证

2026 年 11 月 28 日，移开已有的 `android/` 后，在仓库根目录运行 `npx expo run:android`。Expo 重新生成的 37 个宿主文件与原文件逐一相同，模拟器自动打开首页。修改并还原标题，两次保存都触发了 Fast Refresh，应用进程和 Hermes 调试连接持续可用。

同一天用 `python scripts/gradle.py` 构建独立调试 APK。127 项 JVM 测试、96 项 Android 16 模拟器测试全部通过，应用与 WorkManager 模块通过 Lint。两个 APK 均包含约定的中文字体及字体、图标许可。

## 0.1.0 已有验证

- **晚餐建议和反馈。** 2026 年 11 月 25 日，在 Android 16、API 36.1 模拟器上，用提交 `2a9bfbb8` 的调试包离线录入 E01 和 E02。Q01 首选 16 元的盖饭，依据分别定位到「加班到八点半」和「又加班了」。纠正条件后，周六首选轻食便当，周四首选盖饭。给原决定补记实际吃的热汤面，强制停止应用再冷启动，原决定、两条引文和反馈仍可回查。设备回归还分别验证了先反馈再纠正、先纠正再补反馈两种顺序。[对应设备用例](device/DinnerDetailIntegrationTest.kt)
- **发布候选包。** 0.1.0 候选构建在 API 35 模拟器上完成 96 项调试版仪器测试，随后安装并启动签名 APK。正式版沿用该候选文件。两次运行分别记录了候选验证和原包发布。[候选构建](https://github.com/155TuT/PebblePile/actions/runs/45604399762) · [正式发布](https://github.com/155TuT/PebblePile/actions/runs/45618461469) · [版本与校验值](../docs/engineering/android-build-release.md)

## 保存与修订

| 用例 | 操作 | 预期回执与库内状态 |
| --- | --- | --- |
| K01 首次保存 | 在空库开启自动整理，用新操作号保存 E01 | 返回记录、来源版本、修订号和整理任务。按编号能读回原话。 |
| K02 原样重发 | 保留入口、操作号和完整参数，重发 K01 | 两次回执逐字段一致。库中仍是一条记录、一份来源和一个整理任务。 |
| K03 旧修订 | 先更新记录，再用新操作号和旧 `baseRevision` 提交条件纠正 | 返回 `REVISION_CONFLICT` 和当前修订。重载后可用当前版本再次提交。 |

若沿用 K01 的操作号，把正文改成 E02，核心返回 `INVALID_INPUT`，原因为 `OPERATION_ID_REUSED`。若用户从分享入口再次送入同一经历，则使用新操作号，按下文 D01 核对经历计数。[回执样例](../docs/backend/core-api-receipt-examples.json)

## 晚餐回放

在离线、开启自动整理的空测试库中按顺序操作。等相关记录整理完成后再提问。E01–E03 的原话与时间、Q01–Q03 的逐字提问、C01 的纠正内容均见[固定样例](fixtures/issue10/fixtures.json)。

| 步骤 | 操作 | 核对结果 |
| --- | --- | --- |
| A01 | 在首页保存周一吃热汤面的 E01，退出重开 | 按 `recordId` 找回第一条原话。 |
| A02 | 从系统分享周三吃盖饭的 E02 并确认保存 | 记录库有两次独立的工作日加班经历，两处来源分别可查。 |
| A03 | 保存周日做番茄鸡蛋面的 E03，从记录库回查 | 三条原话均可打开，周日愿意花时间做饭的经历保留在 E03。 |
| A04 | 在新对话问 Q01，展开首选盖饭的依据 | 预算为 20 元，两条依据分别指向 E01、E02 的原话与版本。记下这次的 `decisionId`。 |
| A05 | 新对话问 Q02，给出周日、预算 20 元、可做饭 40 分钟的条件 | 首选番茄鸡蛋面，依据来自 E03。 |
| A06 | 回到 Q01，修改条件为 C01，选「以后按此条件」 | 范围为工作日且加班，回执给出新修订。 |
| A07 | 分别新开对话问周六加班的 Q03 和周四加班的 Q01 | 周六按当前条件首选轻食便当。周四命中纠正后的偏好，首选盖饭。 |
| A08 | 回到 A04，在「选择此前的建议」中选原决定，实际选择填「热汤面」，体验填「省时也省事」，点「保存实际反馈」 | 反馈关联原 `decisionId`，当时建议是盖饭，实际选择是热汤面。用独立空库再走一次，在 A06 之前填写反馈。 |
| A09 | 退出重开，从记录库打开 A04 的记录 | 可回查原问题、原决定的候选与依据、后来的反馈和修订后的条件。 |

保存的算法基线使用 `diet-scene-pack-0.1.0` 和 `local-rules-0.1.0`。Windows 11、JDK 17.0.15 环境中，四个提问各连续回放三次，候选顺序一致，22 元的麻辣烫均超出预算，每次远程推理调用数均为 0。完整顺序和每轮分段耗时见[基线记录](fixtures/issue10/algorithm-baseline.json)。A01–A09 在设备上核对页面与原话。两次独立支持、一次周末例外及分段耗时由 JVM 回放核对。

手工复验 A04、A06 和 A08 时，在大字号、读屏和弹出软键盘的状态下，分别检查能否读清依据归属、完成条件修订和保存反馈。

## 重试、中断与迟到结果

每项使用独立的测试库，记录原任务编号、操作前后的状态、修订与检查点。设备上检查用户可见的原话、标签和反馈，调度与仓储测试再核对租约、写入次数和事务结果。

| 场景 | 操作与预期 |
| --- | --- |
| 重试与重复经历（F01、D01） | 同一保存或反馈原样重发只写一次。用新操作号再次分享 E01，可以增加来源，E01、E02 仍计两次独立经历。R01 描述的是室友，其经历单列为转述。 |
| 进程中断（F02） | 整理中结束测试进程并重开，按原 `jobId` 查看等待或恢复状态。原文可读，接手者从最近的检查点继续，最终标签和证据数量与正常完成一次相同。 |
| 人工排除（T01、F03） | 设备上从 E01 详情排除「加班」，回到记录库按「加班」筛选，核对 E01 已移出、E02 仍可见。算法回放另用「省事」标签核对排除后的支持证据只剩 E02。 |
| 修订后交回旧结果（F04） | 用旧修订启动整理，在阶段提交前完成 C01。按原 `jobId` 查到 `STALE` 状态，旧任务的 `decisionId` 为空，当前条件及修订保留纠正后的值。 |
| 暂停、继续与取消 | 在同一阶段分别暂停或取消，再让旧执行者交回结果。核对暂停原因为 `user_paused`，继续后从检查点恢复。取消后状态保持 `cancelled`，原话可回查。 |
| 写入异常与重试 | 在测试库中注入事务失败，核对记录、来源、任务和回执一起回滚。用同一请求重试，最后各保留一份。双连接争用写锁时，分别记录成功写入或可重试错误。 |

复现问题时，附上 APK 版本与校验值、来源提交、设备、场景包与算法版本、起始库状态、用例编号、实际回执和重现次数。安装失败、确认保存后丢失、建议引用失效、纠正后仍采用旧条件，均属发布阻断项。修复后用同一输入复验，并记录新包的校验值。

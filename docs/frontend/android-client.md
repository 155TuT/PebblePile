# PebblePile Android 客户端

Android 客户端支持 Android 8.0（API 26）及以上设备。打开应用先到欢迎页，侧栏收纳已有对话。目录和搜索都回到首页的一段对话，设置在首页右上。[本地记事本](android-record-flow.md) · [已发布的 0.1.0](../releases/0.1.0.md)

## 应用怎样处理一条记录

1. 首页文字、语音转写和补充材料按当前对话共用一份本地草稿。每次发送先以操作编号保存一条笔记，重复请求返回原回执。首条笔记建立对话，后续笔记接在同一段里。系统分享另行确认。[记录操作](android-record-flow.md)
2. 记录、来源版本、事项、任务和操作回执保存在本机 SQLite。Room 通知可见记录或修订发生变化，记录流、侧栏和搜索据此更新。[本地存储](../backend/android-storage.md)
3. 原话在对话内编辑，按记录修订提交。编辑后的笔记沿用原编号，正文按版本保存。删除先展示依赖影响，确认后隔离记录并交给后台清理。[业务接口](../backend/core-api-contract.md)
4. 每轮回应可提出有当前引文的画像猜测，也可联结较早笔记中的行为，给出推测理由和另一种解释。最新 API 授权允许传递可复用画像、较早本人笔记、最近待核实的跨笔记线索及长期条件。本地规则检查来源、主体与引文。用户从笔记进入核实面板，逐段查看完整原话后确认、修订或排除。设置页展示可复用画像。命名模型负责对话标题，场景任务按适用材料调度。[核实面板](../../src/screens/TagReviewSheet.kt) · [算法](../algorithm/README.md) · [后台调度](../backend/scheduler-android.md)

连接器读取当前有效的个人资料，生成 Markdown 预览。保存时由用户在 Android 系统文件选择器里指定文件，其他 Agent 可按需读取这份快照。[设置实现](../../src/screens/SettingsScreen.kt)

## 笔记排版

原文与模型回应共用 CommonMark 解析和 Compose 文本排版，支持标题、强调、列表、引用、代码块和网页链接。编辑器和剪贴板保留 Markdown 源文。图片显示替代文字。把 LaTeX 写进行内代码或代码块，可按原样阅读公式源码。当前固定版本的解析库 JAR 约 210 KiB。KaTeX 还需 JavaScript 渲染和数学字体，本轮保留原文供后续导出或排版。[显示实现](../../src/screens/NoteMarkdown.kt)

## 源码怎样分工

两套入口共用同一份 Kotlin 客户端。Expo 从根目录的 TypeScript 入口挂载原生视图，用于热刷新和设备联调。独立 Gradle 工程从 `MainActivity` 启动 Compose，用于构建、设备验收和发布。[Expo 应用入口](../../src/App.tsx) · [原生视图](../../modules/pebble-client/) · [Android 入口](../../src/runtime/MainActivity.kt)

`src/` 按职责组织。应用装配和系统入口放在 `runtime/`，接入 Room 和 WorkManager 的代码分别放在 `storage/` 和 `work/`。两个构建入口都从这些目录读取源码和[随包资源](../../assets/android/)。独立构建由 [config/gradle/](../../config/gradle/) 管理，Expo 构建所用的根 `android/` 由 Prebuild 生成。

| 要改的内容 | 位置 |
| --- | --- |
| 首页、对话目录、搜索、记录内编辑与设置 | [src/screens/](../../src/screens/) |
| 共用控件、主题、图标和预览 | [components/compose/](../../components/compose/) · [components/preview/](../../components/preview/) |
| 领域模型、业务接口、修订校验、仓储契约 | [lib/model/](../../lib/model/) · [lib/service/](../../lib/service/) · [lib/repository/](../../lib/repository/) |
| 笔记主题与人物、场景证据、偏好更新和排序 | [lib/algorithm/](../../lib/algorithm/) · [材料、标签与偏好](../algorithm/README.md) |
| 调度状态机、租约和检查点 | [lib/scheduler/](../../lib/scheduler/) · [调度规则](../backend/scheduler-core.md) |
| 应用装配、Room 数据库存取、系统唤醒 | [src/runtime/](../../src/runtime/) · [src/storage/](../../src/storage/) · [src/work/](../../src/work/) |
| 共用工具、构建参数和版本 | [utils/](../../utils/) · [config/](../../config/) |

应用启动时 `PebblePileApplication` 创建共享的 `CoreApi`。Android 接入层将记录操作交给本地核心，将资料变化接到 Room 和后台调度。界面偏好和草稿分别保存到应用私有设置，发送草稿按对话保存操作号。编辑已有笔记时，未确认的改稿按记录编号留在进程内；保存或取消会清理这份改稿。[应用装配](../../src/runtime/PebblePileApplication.kt) · [业务接入](../../src/runtime/AndroidCoreApi.kt) · [草稿存储](../../src/runtime/CaptureDraft.kt)

本地联调见[开发指南](../engineering/development.md)，单元测试和设备用例见[测试说明](../../test/README.md)，签名与版本管理见[构建与发布](../engineering/android-build-release.md)。

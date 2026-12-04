# PebblePile Android 客户端

Android 客户端支持 Android 8.0（API 26）及以上设备。首页以一个记录流保存笔记并显示回应。左侧日期树和独立搜索共用笔记详情。设置收纳模型接入、个人资料导出和外观。[本地记事本](android-record-flow.md) · [已发布的 0.1.0](../releases/0.1.0.md)

## 应用怎样处理一条记录

1. 首页文字、语音转写和补充材料共用一份本地草稿。每次发送先以操作编号保存一条笔记，重复请求返回原回执。首页继续显示原话和提要。系统分享另行确认。[记录操作](android-record-flow.md)
2. 记录、来源版本、事项、任务和操作回执保存在本机 SQLite。Room 通知可见记录或修订发生变化，记录流、侧栏和搜索据此更新。[本地存储](../backend/android-storage.md)
3. 详情按记录修订保存标题与正文。编辑后的笔记沿用原编号，正文按版本保存。删除先展示依赖影响，确认后隔离记录并交给后台清理。[业务接口](../backend/core-api-contract.md)
4. 自动整理从原话中提取命中的主题和明确提到的人物。开启模型接入后，适配器注入总结笔记的系统指令，在上下文预算内装入原文和用户设定的条件。回应和标签保留记录归属，场景任务另按适用材料调度。[算法](../algorithm/README.md) · [后台调度](../backend/scheduler-android.md)

连接器读取当前有效的个人资料，生成 Markdown 预览。保存时由用户在 Android 系统文件选择器里指定文件，其他 Agent 可按需读取这份快照。[设置实现](../../src/screens/SettingsScreen.kt)

## 源码怎样分工

两套入口共用同一份 Kotlin 客户端。Expo 从根目录的 TypeScript 入口挂载原生视图，用于热刷新和设备联调。独立 Gradle 工程从 `MainActivity` 启动 Compose，用于构建、设备验收和发布。[Expo 应用入口](../../src/App.tsx) · [原生视图](../../modules/pebble-client/) · [Android 入口](../../src/runtime/MainActivity.kt)

`src/` 按职责组织。应用装配和系统入口放在 `runtime/`，接入 Room 和 WorkManager 的代码分别放在 `storage/` 和 `work/`。两个构建入口都从这些目录读取源码和[随包资源](../../assets/android/)。独立构建由 [config/gradle/](../../config/gradle/) 管理，Expo 构建所用的根 `android/` 由 Prebuild 生成。

| 要改的内容 | 位置 |
| --- | --- |
| 首页、日期树、搜索、详情、设置 | [src/screens/](../../src/screens/) |
| 共用控件、主题、图标和预览 | [components/compose/](../../components/compose/) · [components/preview/](../../components/preview/) |
| 领域模型、业务接口、修订校验、仓储契约 | [lib/model/](../../lib/model/) · [lib/service/](../../lib/service/) · [lib/repository/](../../lib/repository/) |
| 笔记主题与人物、场景证据、偏好更新和排序 | [lib/algorithm/](../../lib/algorithm/) · [材料、标签与偏好](../algorithm/README.md) |
| 调度状态机、租约和检查点 | [lib/scheduler/](../../lib/scheduler/) · [调度规则](../backend/scheduler-core.md) |
| 应用装配、Room 数据库存取、系统唤醒 | [src/runtime/](../../src/runtime/) · [src/storage/](../../src/storage/) · [src/work/](../../src/work/) |
| 共用工具、构建参数和版本 | [utils/](../../utils/) · [config/](../../config/) |

应用启动时 `PebblePileApplication` 创建共享的 `CoreApi`。Android 接入层将记录操作交给本地核心，将资料变化接到 Room 和后台调度。界面偏好和草稿分别保存到应用私有设置，草稿操作号随正文一同保留。[应用装配](../../src/runtime/PebblePileApplication.kt) · [业务接入](../../src/runtime/AndroidCoreApi.kt) · [草稿存储](../../src/runtime/CaptureDraft.kt)

本地联调见[开发指南](../engineering/development.md)，单元测试和设备用例见[测试说明](../../test/README.md)，签名与版本管理见[构建与发布](../engineering/android-build-release.md)。

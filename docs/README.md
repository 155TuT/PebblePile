# 叠石 · 项目文档

从[本地记事本](frontend/android-record-flow.md)开始，写下第一条笔记，读到回应，从侧栏找回原文，再了解怎样把个人资料交给其他 Agent。运行当前代码见[开发指南](engineering/development.md)，已发布功能见[版本说明](releases/0.1.0.md)。

## 产品与调研

- [产品需求](product/prd.md)说明用户怎样从一条原话积累经历，又怎样在下次做决定时用到它。
- [产品与技术调研](product/research.md)记录产品选择和技术依据。[用户研究](product/user-research.md)保留访谈提纲、对照方法与固定样例。
- [早期产品材料](recipe/)保留课程项目初期的菜谱方案、答辩反馈和讨论记录。

## 设计与前端

- [本地记事本](frontend/android-record-flow.md)按保存、查找、修改和删除讲解实际操作。[Android 客户端](frontend/android-client.md)说明页面怎样调用本地核心，以及 Expo 与独立 Android 工程怎样共用实现。
- [信息架构](frontend/information-architecture.md)和[移动端原型](frontend/prototype-design.md)说明欢迎页、对话目录、记录内编辑、搜索和设置的分工。[Paper 原型](https://app.paper.design/file/01M41JA45T3KFWNYX3GFW8SB5Q/p-5-0) · [本地点击导览](../assets/prototype/index.html)
- [VI 规范](vi-design.md)定义字体、颜色、间距和组件状态。[Compose 共用组件](android-components-compose.md)说明这些规则在 Android 上的实现与验证。[视觉选择记录](frontend/design-decisions.md) · [设计 token](../assets/design-tokens.json) · [字体与图标](../assets/README.md)

## 本地后端

- [业务接口](backend/core-api-contract.md)说明页面怎样读写记录、处理版本冲突、预览并确认删除。[回执样例](backend/core-api-receipt-examples.json)
- [Android 本地存储](backend/android-storage.md)说明 Room 事务、来源版本、删除隔离和数据库升级。[数据库设计](backend/database-design.md)保留完整的数据关系与设计目标。
- [调度状态机](backend/scheduler-core.md)说明后台任务的状态和检查点。[Android 后台任务](backend/scheduler-android.md)说明 WorkManager 怎样唤醒任务和恢复进度。
- [系统设计](backend/system-design.md)和[模型图](diagrams/)说明记录、证据、个人认识和任务如何协作。

## 算法

- [材料、标签与偏好](algorithm/README.md)说明哪些内容来自用户，哪些结果由算法生成，以及如何追溯依据。
- [晚餐排序样例](algorithm/dinner-ranking.md)记录当前场景包的提取、更新和排序规则。[固定输入与预期](../test/fixtures/issue10/README.md)

## 工程与验证

- [Android 开发指南](engineering/development.md)介绍工具链、模拟器、热刷新与断点调试。
- [测试说明](../test/README.md)列出业务、存储、算法和设备测试入口。[构建与发布](engineering/android-build-release.md)说明怎样生成、签名和核对 APK。
- [参与说明](../CONTRIBUTING.md)收录目录职责、设计资产维护和协作流程。[AI 协作约定](../AGENTS.md)

# Android 共用组件

叠石的对话页、侧栏、搜索和设置共用 `PebbleComponentTheme`。页面持有草稿、选中项和业务回执，组件接收当前值，并通过回调把用户操作交给页面。控件的颜色、字体、凸凹表面和焦点样式沿用项目 VI。[移动端原型](frontend/prototype-design.md) · [VI 组件配方](vi-design.md#7-正式组件配方) · [基础样张](../assets/vi/components.png) · [系统样张](../assets/vi/system-components.png)


颜色模式保存在本机，默认跟随系统。「颜色模式」行左侧放调色板图标和标题，右侧以一个滑块标出系统、浅色或深色，三个选项各用单选语义。主题为当前页面及浮层提供同一个色板，Markdown 链接、编辑选区、系统栏和凹凸边缘都从色板取色。

## 页面与组件

| 页面 | 组件与行为 |
| --- | --- |
| 首页 | 从欢迎页写下第一条记录，或点左上角打开旧对话。右上角齿轮进入设置。`PebbleComposer` 左下角的加号打开系统文件选择器，右下角在有正文或附件时显示发送。点推荐卡后可从提示词末尾续写，输入框向上长至五行，再在框内滚动。原话下方显示时间、编辑和复制，长按也能在原位修改 Markdown。回应和记忆各有自己的状态。 |
| 对话树与搜索 | 侧栏按日期排列对话，点行回到对话，长按改名或删除。侧栏顶部的搜索图标进入独立搜索页，用 `PebbleSearchField` 输入关键词，也可组合主题、人物和事项状态。 |
| 证据组件 | `PebbleQuote` 展示原话，`PebbleEvidenceCard` 和 `PebbleEvidenceSource` 展示条件、起源与引文。`PebbleSheet` 承载标签依据，`PebbleChoiceTile` 供用户选择“仅本次”或“以后按此条件”。 |
| 设置 | `PebbleSettingsRow` 的图标距卡片左缘 16 dp，图标与文字再隔 16 dp。「文字大小」使用大小两个 T 的字号图标，字号滑轴与上方颜色轨道两端对齐。标准字号下两条轨道均宽 152 dp，颜色轨道高 36 dp，每档的触点至少 48 × 48 dp。API 接入分别填写回应模型和标题模型。项目链接、版权与许可直接列在关于分组。 |
| 回执与进度 | `PebbleToast` 给出即时提示，`PebbleStatusBadge` 显示状态，`PebbleBanner` 保留等待原因和下一步操作。保存回执表示原话已经写入。整理进度跟随对应任务，整理失败时可以保留原记录并重试。 |

输入字段用 `PebbleInput` 的常显标签、帮助文字和错误提示。提交按钮可通过 `busy` 和 `busyLabel` 显示进度。图标按钮提供动作名称，菜单与触发按钮放在同一个 `Box`。系统栏、软键盘避让和滚动空间由页面处理。[操作与输入](../components/compose/PebbleControls.kt) · [页面容器](../components/compose/PebbleLayout.kt) · [选择控件](../components/compose/PebbleSelection.kt) · [浮层](../components/compose/PebbleOverlays.kt)

## 依据怎样回到原话

每条引文带有记录编号、来源编号、来源版本和原文区间。点击“查看原文”时，页面按 `recordId` 和 `SourceRef` 回查来源，把 Unicode 码点的半开区间 `[start, end)` 换算为字符串下标，再高亮对应文字。来源失效时，该引文显示原因，其余有效引文仍可打开。纠正遇到版本冲突时，页面保留草稿，供用户对照最新条件再提交。[依据与反馈组件](../components/compose/PebbleComponents.kt) · [业务接口](backend/core-api-contract.md)

## 表面、字体与触点

同一条记录可以同时带有三种标签表现。只展示分类时，使用平面标签。点击可查看依据时，传入 `onClick`，标签凸起。用于筛选时，传入 `selected` 和 `onSelectedChange`，选中后下凹并显示勾选标记。待核对标签使用当前主题的警告前景与底色，并标出“待核对”。

单选组的当前项内凹。正文、记录胶囊与搜索输入框持续内凹。独立操作按钮平时凸起，按住时下凹。气泡下的编辑和复制作为行内操作平放，按住时下凹。卡片、引文与行内提示用底色分组。带动作的引文在读屏时提供“查看原文”操作。[状态矩阵](vi-design.md#6-新拟物表面阴影与层级)

每个独立凸起控件先在触点四周留出 8 dp，再把高光和投影裁在自己的范围内。控件用 `onDrawBehind` 绘制表面，文字、图标和光标在其上绘制。按钮触点至少为 48 × 48 dp。常态控件用阴影区分凸凹。输入错误显示 1 dp 边线，键盘焦点环宽 2 dp、外偏移 3 dp。深色功能图标统一使用浅苔绿。[设计值](../assets/design-tokens.json) · [表面与阴影](../components/compose/PebbleRelief.kt)

中文随包使用霞鹜文楷 Regular 400 和 Medium 500。设计稿的英文使用 Leftist Mono Serif 400，当前 APK 的英文和数字使用系统无衬线 400。Leftist 的嵌入授权仍待确认。功能图标取自固定版本的 Iconoir Regular，Android 矢量资源保留 24 × 24 视图与原描边。[文字实现](../components/compose/PebbleTypography.kt) · [字体与许可](../assets/fonts/README.md) · [图标映射](../assets/icons/manifest.json)

## 小屏与大字号复验

设备用例比较凸起按钮和内凹输入框的上下边缘亮度，并逐像素比较按钮出现前后紧邻它的一行中英文字。[组件设备用例](../test/device/PebbleComponentsTest.kt)

以下截图来自 v1.3 的 Android 16（API 36）模拟器，屏幕为 360 × 800 dp。该版本在系统字号 100% 和 200% 下各通过 11 项组件用例。

- 输入区切换方式后保留草稿。弹出软键盘时，输入框可同时显示焦点和错误边界。[输入区](testing/issue3/vi-capture-360.png) · [键盘与输入焦点](testing/issue3/vi-keyboard-360.png)
- 底部面板为系统手势条留出空间。标签和引文各自保留点击动作，放大字号后可滚动查看。[标签、回执与依据](testing/issue3/vi-feedback-360.png) · [200% 字号面板](testing/issue3/vi-sheet-360-large.png)
- 两种字号的完整组件样例用于对照换行、选中态和触点。设备上复验读屏时，逐项核对动作名称、状态播报和关闭弹层后的焦点。[100% 字号](testing/issue3/components-360.png) · [200% 字号](testing/issue3/components-360-large.png) · [来源弹窗](testing/issue3/source-360-large.png)

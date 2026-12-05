<h1 align="center">
  <img src="assets/app-icon.svg" width="40" height="40" alt="">
  PebblePile · 叠石
</h1>

<p align="center">移动端本地优先的个人记忆与偏好建模服务</p>

<p align="center">
  <a href="https://github.com/155TuT/PebblePile/releases/tag/v0.1.0">下载 Android 版</a> ·
  <a href="#本地开发">本地开发</a> ·
  <a href="docs/README.md">项目文档</a> ·
  <a href="LICENSE">MIT License</a>
</p>

叠石是一个本地优先的个人记事本，也是福州大学软件工程团队项目。你可以先把临时想到的事、课堂笔记或一段原话记在手机上，过几天搜回来，接着修改。我们希望这些积累下来的材料还能帮助你做决定，并让你随时看清、纠正一条建议的依据。

## 体验叠石

当前开发版支持 Android 8.0 及以上设备。可以用一条自己的笔记试一遍。

1. 首次打开时可以先选使用目的，再接入模型。每一步都可以跳过。点欢迎页的问题卡可先改提示词再发送，或自己写下「周三去图书馆还书」，再补一条书名。两条笔记收在同一段对话里，各自保留时间、回应和记忆处理状态。左下加号可以附上图片、PDF 或 Word 文档。发送前可点开预览或移除；发送后，原件随笔记保存在本机，已接入的回应模型读取本条材料。
2. 点左上角找回这段对话，也可以用侧栏的搜索图标查「图书馆」。点结果回到原话，长按把周三改成周四。
3. 长按侧栏的对话名可改名或删除整段。在「设置 → 本地数据」可以保存单条或全部笔记的 Markdown 文件。在「连接器」可以预览并导出给其他 Agent 的个人资料。[记事本操作说明](docs/frontend/android-record-flow.md)

也可以写下「开会时我喜欢先看结论」。点回应右侧的更多，选「核对标签」，打开画像判断查看它引用的原话，确认或改成“仅限时间紧的汇报”。以后在设置的「记忆与偏好」里点依据，可以回到这条笔记。接入模型后，写下一条笔记时，叠石会选出相关的旧笔记、可复用的画像和待核实的线索，交给模型一起参考。[互动画像规则](docs/algorithm/interactive-profile.md) · [多轮实测](test/interactive_profile_benchmark/)

如果两条记录里的行为可能出于同一种考虑，叠石可以猜出这个原因。点开判断能看到本次和上次各自的原话，以及还有什么别的解释。下一条记录换了场景，也可以检验这条认识是否适用。[跨记录推断与前后对照](docs/algorithm/cross-record-inference.md)

已发布的 [0.1.0 稳定版](https://github.com/155TuT/PebblePile/releases/tag/v0.1.0)提供当时的记录、回查和饮食建议体验。[0.1.0 版本说明](docs/releases/0.1.0.md)

页面设计见 [Paper 移动端原型](https://app.paper.design/file/01M41JA45T3KFWNYX3GFW8SB5Q/p-5-0)。下载仓库后可在浏览器打开[本地点击导览](assets/prototype/index.html)。

## 本地开发

首次开发需要准备 Android 工具链，并在 Android Studio 里创建一台虚拟手机。以后在仓库根目录运行 Expo 即可打开叠石。

1. 安装 Node.js 22.x（项目最低要求 20.19.4）、OpenJDK 17 和 Android Studio。项目的环境检查和原生构建脚本使用 Python 3.9 或更新版本。[工具下载与版本](docs/engineering/development.md#安装开发工具)
2. 在 Android Studio 的 **SDK Manager** 安装 Android SDK Platform 36 和 35、对应构建工具、NDK、CMake 和模拟器。设置 `JAVA_HOME`、`ANDROID_HOME`，再把 JDK 的 `bin` 和 SDK 的 `platform-tools`、`emulator` 加入 PATH。[SDK 组件清单](docs/engineering/development.md#安装-android-sdk) · [环境变量设置](docs/engineering/development.md#配置环境变量)
3. 在 **Device Manager** 创建一台 API 36 虚拟手机。打开终端进入仓库根目录，检查本机环境，再按锁文件安装依赖。[创建模拟器](docs/engineering/development.md#创建模拟器)

```sh
python scripts/check-android-env.py
npm ci
```

准备完成后，用一条命令生成 Android 宿主、编译并安装开发包、启动 Metro。模拟器打开首页后即可录入第一条记录。

```sh
npx expo run:android
```

保存 TypeScript 文件后，Fast Refresh 会更新正在运行的页面。开发包已安装时，下次只改 TypeScript 可用 `npx expo start --android --dev-client`。改动 Kotlin、Room 或原生模块后则需重新运行 `npx expo run:android`。

[断点调试与常见问题](docs/engineering/development.md#热刷新与调试)

## 目录结构

```text
PebblePile/
├── .github/workflows/       # Android 检查、签名构建与发布
├── android/                 # Expo 在本地生成的 Android 宿主
├── assets/                  # 品牌、设计 token、字体、图标和原型导览
│   └── android/             # 应用打包使用的资源与许可
├── components/              # 共用 Compose 控件、主题与预览
├── config/                  # Expo 宿主生成插件、应用版本
│   └── gradle/              # 独立 Android 工程、模块配置与 Gradle Wrapper
├── docs/                    # 项目文档索引、产品设计、开发与发布指南
├── lib/                     # Kotlin 领域模型、仓储契约、业务、算法与调度
├── modules/pebble-client/   # Expo 与原生客户端之间的桥接
├── scripts/                 # Python 环境检查、构建与资产维护脚本
├── src/
│   ├── App.tsx              # React 应用入口
│   ├── runtime/             # 应用装配、系统分享与任务分派
│   ├── screens/             # 首页、对话目录、搜索与设置
│   ├── storage/             # Room 数据库、迁移与仓储实现
│   └── work/                # WorkManager 唤醒与重试
├── test/                    # 单元和设备测试、固定样例与发布校验
├── utils/                   # 跨模块共用工具
├── app.json                 # Expo 应用配置
├── CONTRIBUTING.md          # 参与说明
└── AGENTS.md                # AI 协作约定
```

要单独构建 APK 可从仓库根目录运行 `python scripts/gradle.py :app:assembleDebug`。

开发者可以从电脑命令行通过 ADB 将调试包配对到本机 Codex，再从首页写一条测试笔记。[启动步骤与模拟器实测](docs/engineering/codex-android-debug.md)

当前画像算法为 `interactive-profile-4`。在仓库根目录运行 `python -B test/interactive_profile_benchmark` 可核对算法源码、题本与实测记录，加 `replay` 可在本地重建 40 份模型输入及写入回执。[当前 benchmark](test/interactive_profile_benchmark/README.md)

[客户端工程说明](docs/frontend/android-client.md) · [构建、签名与发布](docs/engineering/android-build-release.md)

## 参与协作

协作前阅读 [参与说明](CONTRIBUTING.md) 与 [AI 协作约定](AGENTS.md)。修改设计时，同步受影响的说明、Paper 画板与本地资产。

## 许可证

仓库采用 [MIT License](LICENSE)。字体与图标的来源和许可见对应资产说明。

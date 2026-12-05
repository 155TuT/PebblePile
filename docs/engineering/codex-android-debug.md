# 在 Android 开发包里用本机 Codex 回应笔记

调试包通过 ADB 使用电脑上已登录的 Codex CLI。手机先保存笔记，再生成回应和整理记忆。两种接入共用提示词、回应材料、解析和画像规则。电脑将本机为这一轮选出的材料交给 Codex 在线服务，使用当前账号的额度。发布包使用设置中保存的 HTTPS 接口。

## 在终端配对

用 `adb devices -l` 找到已授权的测试设备，安装 Android 开发包。在电脑上用 `codex login status` 核对登录状态，确认账号可以使用 `gpt-6.2-sol`。将下面的设备编号换成实际值。

```powershell
$serial = 'emulator-5554'
python scripts/codex_debug_bridge.py serve --serial $serial
```

终端显示 `paired` 后，在设备上写一条测试笔记。脚本会生成临时口令，在设备和电脑间转发本机 8765 端口，并通过开发包专用的 ADB 接口配对。Expo 开发宿主在相同命令后加 `--package com.pebblepile.mobile.dev`。电脑只监听回环地址。调试回应读取本条文字、长期条件，以及本机选出的本人历史、可复用画像和待核实线索。带附件的笔记保存在手机。解除调试配对并配置能读取该格式的 API 后，可在笔记中重试。命名只读取首条笔记。[开发包连接](../../src/connection/debug/CodexConnection.kt) · [调试桥](../../scripts/codex_debug_bridge.py)

按 Ctrl+C 结束后，脚本会解除配对、撤销转发并恢复之前的 API 设置。可以在另一终端用 `status` 核对设备状态。桥意外退出后，用 `unpair` 完成清理。对接已有的本地桥时，用 `pair` 在终端输入它的口令。命令接受同一个 `--serial` 参数。开发包仅接受 ADB shell 的配对请求，口令加密保存在设备上。

## 验证三轮真实回应

在空的测试模拟器上安装开发包和设备测试包，启动桥，再从另一终端运行下面的用例。测试通过已配对的连接发送三条虚构记录。若第二条形成跨笔记认识，会打开核实面板和较早的原文。测试结果在应用私有目录 `files/codex-live-evidence`。

```powershell
adb -s $serial shell am instrument -w -e listener com.pebblepile.android.NotebookTestSession -e class com.pebblepile.android.CodexDebugLiveFlowTest -e pebbleLiveCodex true com.pebblepile.android.test/androidx.test.runner.AndroidJUnitRunner
```

## 2026-12-05 模拟器实测

在空数据盘的 Android 16（API 36）模拟器上，通过触摸设置、发送按钮、画像判断和原文链接完成三轮记录。中文输入通过首页可编辑控件录入。设备上的开发包与本地构建产物 SHA-256 均为 `3df4cfb63c7987c1e016cde3e31a0cf2af5d57b8d711b2db837f3eb45fd5445a`。电脑端使用已登录的 Codex CLI 0.173.0-alpha.4.1、`gpt-6.2-sol` 和低推理设置。截图按模拟器设置显示 GMT。[三条原文、真实回复、来源版本和请求计数](../testing/codex-v4/session.json)

| 从首页写下的记录 | 屏幕与写入结果 | 本轮发给 Codex 的材料 |
| --- | --- | --- |
| 在纸坊试印两张纸，并排后选了笔画更清楚的那张 | 收到回应，另生成对话名。本轮没有形成画像候选。 | 本条原文 |
| 在装帧课试做两本样册，选翻开时更平整的那本 | 出现一条待核实判断“选材料时倾向并排比较样品，按实际用途决定”。点开可以看到两次选择各自引用的原句，再点较早引文可读整条试印笔记。 | 本条原文、1 条旧记录 |
| 给路线图选字体，印厂只能寄一页，要风格说明还是相同站名的两种字样 | 建议在同一页按实际字号和底色并排印两种字样，选笔画密的站名来试。回应主动援引了第一次比纸样的经历。 | 本条原文、2 条旧记录、1 条待核实认识 |

第二轮识别出的原因是，做成实样可能有助于避免误判成品效果。另一种解释是样品刚好在手边，用户未必愿意专门打样。该轮回应直接陈述判断并保留不确定性。整个过程中没有人工确认；第三轮发出时正式画像仍为 0 条。三次笔记请求和一次命名均返回 HTTP 200。停用调试并从目录重开后，仍能读到两处依据和完整建议。[画像核实](../testing/codex-v4/evidence.webp) · [推测理由及其他解释](../testing/codex-v4/reason.webp) · [点击回看较早原文](../testing/codex-v4/original.webp) · [换场景后的建议](../testing/codex-v4/transfer.webp)

这条记录验证了认识能写入、回查并进入下一轮。因为第三轮同时带有原文，它本身无法说明这张卡给选择带来了多少增益。测量增益仍使用固定的八人两轮移卡对照。[当前 benchmark](../../test/interactive_profile_benchmark/README.md)

点击过程中还定位了两处故障。Codex CLI 在回合开始前发出的启动诊断，曾让有效回答返回 HTTP 502；现在回合前诊断和回合中的工具调用、执行错误分别处理。另一处是写入已成功时，首页清理输入焦点偶尔在非界面线程执行，导致显示“保存失败”。修正后，连续发送三条的离线回归由失败转为通过，真正写入失败时也能用同一操作号重试。最终通过 159 项应用 JVM 测试、6 项桥接检查、13 项设备回归及 1 项真实 Codex 触摸测试，Release Kotlin 编译通过。[保存和重试用例](../../test/device/PageRecoveryTest.kt) · [调试桥用例](../../test/debug_bridge/test_codex_debug_bridge.py)

# 在 Android 开发包里用本机 Codex 回应笔记

调试桥让手机或模拟器上的开发包使用电脑上已登录的 Codex CLI，无需填写模型 API Key。配对后，首页仍然先写入笔记，再生成回应和整理记忆。笔记的提示词、发送材料结构、回应解析、画像规则与核实入口与 API 模式相同。电脑将已授权的材料转给 Codex 在线服务，使用当前账号的额度。发布包使用原有的 HTTPS 接入。

## 配对一次开发会话

1. 在电脑上确认 `codex login status` 显示已登录，当前账号可使用 `gpt-6.2-sol`。从仓库根目录运行 `python scripts/gradle.py :app:assembleDebug`，将开发包装到目标设备。
2. 在终端运行 `python scripts/codex_debug_bridge.py`，保持窗口打开，记下本次临时配对口令。
3. 运行 `adb devices -l` 找到目标设备，执行 `adb -s <设备编号> reverse tcp:8765 tcp:8765`。
4. 打开「设置 → API 接入 → 本机 Codex 调试」，阅读发送范围，输入口令，点「启用 Codex 调试」。页面显示「已启用本机 Codex 调试」后，返回首页发送笔记。首条笔记也会触发对话命名。
5. 结束时在同一页面停用调试，取回之前保存的 API 设置。在终端按 Ctrl+C 停止桥，运行 `adb -s <设备编号> reverse --remove tcp:8765` 撤销转发。下次用桥重新生成的口令配对。

桥只监听电脑的 `127.0.0.1:8765`，开发包仅向设备本机的固定路径发送调试请求。配对口令与 API 密钥分开保存，设备用 Android Keystore 中的密钥加密。授权范围包括本条记录、较早的本人笔记、适用画像和待核实线索。桥在空的临时目录中启动 Codex，逐条处理，终端显示 HTTP 状态与各类材料的条数。标题请求仅带首条笔记，标题与回应使用同一模型。[Android 调试连接](../../src/connection/debug/CodexConnection.kt) · [主机调试桥](../../scripts/codex_debug_bridge.py)

## 复跑真实点击

用空的测试模拟器安装独立开发包和设备测试包。启动桥并完成 ADB 转发后，在 PowerShell 执行以下命令。测试会自己点开设置配对，在首页发送三条虚构记录；若第二条形成跨笔记认识，还会打开核实面板和较早原文。设备上的结果位于应用私有目录 `files/codex-live-evidence/`。常规设备回归会跳过这项需要真实模型的测试。[触摸用例](../../test/device/CodexDebugLiveFlowTest.kt)

```powershell
$serial = Read-Host 'adb devices 中的测试设备编号'
python scripts/gradle.py :app:assembleDebug :app:assembleDebugAndroidTest
adb -s $serial install -r build/native/app/outputs/apk/debug/app-debug.apk
adb -s $serial install -r -t build/native/app/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$pair = Read-Host '调试桥本次配对口令'
adb -s $serial shell am instrument -w -e class com.pebblepile.android.CodexDebugLiveFlowTest -e pebbleDebugPair $pair com.pebblepile.android.test/androidx.test.runner.AndroidJUnitRunner
Remove-Variable pair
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

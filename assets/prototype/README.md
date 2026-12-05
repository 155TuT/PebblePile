# 原型导览

用浏览器打开 [index.html](index.html)。关闭初次使用向导进入欢迎页。点问题卡后光标停在提示词末尾，可以接着写。草稿长到五行后在框内滚动。点加号可选择多张图片和文档，发送前可预览、移除。发送首条笔记后进入对话，之后可从左上角的对话树找回原文和附件。长按对话或按 Shift + F10 可改名、删除。在对话的「笔记操作」中打开画像、标签或本地数据。右上角设置可以选择外观和模型，也可以进入连接器，阅读并下载虚构资料的 Markdown 示例。

[当前动作清单](source/manifest.json)和同目录的 JSX 对应各个页面与操作状态。首次配置分为使用目的和模型接入两步。模型页可用演示密钥走完保存流程。浏览器导览可直接看图，PDF 交给浏览器阅读，Office 文件可保存到本机打开。Android 客户端调用手机上对应的文档应用。本地数据页可导出单条或整本笔记。点「重新开始」可恢复示例。此前的建议、反馈与纠正保存在[历史场景清单](source/legacy-scenes.json)。字体沿用[仓库许可](../fonts/README.md)。

在仓库根目录生成当前导览。

```powershell
python scripts/build-prototype-preview.py
```

更新 Paper 后，以 inline-styles 导出含节点编号的 JSX。保留画板宽高，去掉画布上的绝对定位。动作清单给每个图标、输入框、字号滑杆和返回路径绑定行为。用 `--check` 核对节点与目标。

要查看历史设计，可运行 `python scripts/build-prototype-preview.py --manifest assets/prototype/source/legacy-scenes.json --output .build/prototype/legacy`，然后打开生成的 index.html。

截图和验证报告保存在忽略目录 `.build/prototype/`。

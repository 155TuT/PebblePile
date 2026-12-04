# 原型导览

用浏览器打开 [index.html](index.html)。从欢迎页写下第一条笔记，再从左上角的对话树找回。长按一段对话或按 Shift + F10 展开改名、删除菜单。在首页修改原文，或从右上角设置选择字号和模型。从设置进入连接器，可以下载虚构资料的 Markdown 示例。导览在本机运行，重开页面可从样例重新开始。

[当前动作清单](source/manifest.json)和同目录的 JSX 对应十张现行画板。此前的建议、反馈与纠正保存在[历史场景清单](source/legacy-scenes.json)。两套画板分别生成导览，历史场景沿用原始虚构资料。字体沿用[仓库许可](../fonts/README.md)。

在仓库根目录生成当前导览。

```powershell
python scripts/build-prototype-preview.py
```

更新 Paper 后，以 inline-styles 导出含节点编号的 JSX。保留画板宽高，去掉画布上的绝对定位。动作清单给每个图标、输入框、字号滑杆和返回路径绑定行为。用 `--check` 核对节点与目标。

要查看历史设计，可运行 `python scripts/build-prototype-preview.py --manifest assets/prototype/source/legacy-scenes.json --output .build/prototype/legacy`，然后打开生成的 index.html。

截图和验证报告保存在忽略目录 `.build/prototype/`。

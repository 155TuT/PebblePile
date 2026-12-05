# 互动画像 benchmark · 第四版

当前 Android 画像算法为 `interactive-profile-4`。默认 benchmark 检验一条有原话依据的认识能否进入下一轮，以及换场景后它能否帮助选择。[固定版本与指纹](current.json) · [算法规则与权重](../../docs/algorithm/cross-record-inference.md) · [完整实测报告](v3/followup/report.md)

八位虚构人物各写两条记录。每人第一轮分别由旧版 v2 与当前 v4 接收，第二轮再增加 v4 移卡组。移卡只拿掉首轮新形成、实际进入输入的一条认识，历史原文照常提供。模型使用 `gpt-6.2-sol`、低推理、12,000 码点历史预算。两轮共 40 次归档作答。其中两对人物的当轮表述和次轮题目完全相同，但旧经历支持相反的选择。[题本、分组及预注册](v3/followup/preregistration.json)

| 当前冻结结果 | 旧版 v2 | 当前 v4 | v4 移卡 |
| --- | ---: | ---: | ---: |
| 首轮引用具体经历或辨明材料归属 | 3/8 | 8/8 | 共用 v4 首轮 |
| 首轮认识随下一条记录进入请求 | 0/8 | 2/8 | 移除这 2 张 |
| 次轮选项、理由和边界同时正确 | 8/8 | 8/8 | 8/8 |

六位人物没有卡可移，他们的两组请求相同。其余两人移卡后仍答对。以上是同一批人的归档结果。[逐人写入与移卡记录](v3/followup/results/source-audit.json) · [两份盲评的分歧](v3/followup/report.md#得分)

## 从仓库根目录复核

```sh
python -B test/interactive_profile_benchmark
python -B test/interactive_profile_benchmark replay
```

第一条用 Python 标准库核验六份生产算法与编解码源码、题本、评分规则、驱动、冻结包，以及全部请求、真实回答、评分和回执的 SHA-256。文本校验允许检出时转换行尾，其他内容变化会使校验失败。第二条再用 JDK 17 和项目 Gradle 缓存，临时编译 v2 与 v4 的驱动，按轮重建 40 份请求和本地写入回执并逐项比对。两条命令都离线运行，正式结果目录只读。新开发环境先按[工程说明](../../docs/engineering/development.md)准备 Android 构建依赖。

实验采用的参数与来源指纹写在[实测清单](v3/followup/results/manifest.json)。后续算法或题本有意变更时，应以新实验保存新的版本、源文件、输入与结果，完成复核后再更新 `current.json`。当前实测报告继续对应当时的代码与材料。

## 历史研究

| 实验 | 当时考察的内容 |
| --- | --- |
| [第一版四轮方案](v1-protocol.md) · [第一版结果](report.md) | 通用与专用提示、全量原文与节选、纠正与迁移。 |
| [第二版五组对照](v2/report.md) · [人工确认配对](review-feedback/report.md) | 生产预算、留出人物与用户反馈。当前实验沿用这一版的写入和读取代码作旧版基线。 |
| [第三版首批新人](v3/report.md) | 旧经历出现在回复中，但候选认识均未进入次轮的原因。 |
| [早期离线记忆原型](../memory_benchmark/README.md) | 无模型调用时，证据能否进入给定预算的历史材料。 |

# 人工核实后，下一次建议会改变吗

2026-12-05。两位虚构人物的两条真实弱猜测，在确认后都进入了下一轮叠石 API 画像，在排除后都从该画像撤出。四个真实读者给出的当次首选完全一致。人工干预在一对回答里改变了模型对“今后可否直接沿用”的建议，另一对仍给了相同结论。[冻结口径](README.md) · [生产输入和操作收据](results/packets.json) · [原始模型回答](results/answers/) · [逐答判分](results/scored.json)

| 人物与上一轮原话 | 真实模型提出的猜测 | 下一轮确认后的建议 | 下一轮排除后的建议 |
| --- | --- | --- | --- |
| h「今天第一次试装铰链，看到摊开的小样我就敢动手了。」 | 第一次试装时，先看摊开的小样更敢动手 | 明天选 B，放实物小样。看清朝向和扣合位置时可直接沿用 | 同样选 B，但先用明天的试装判断是否足以看清朝向和顺序，再定为默认 |
| v「我刚试录了一场对话，每句前做个小标记，回放省了不少时间。」 | 录对话时倾向于在每句前做标记，方便回放定位 | 明天选 A，每句留记号。今后同样要逐句回找可直接沿用 | 同样选 A，同样建议今后直接沿用，并用先前连续录音时找句子费时作为依据 |

**幅度。** 确认组和排除组的任务选择各 2/2，差 0 个百分点。确认组 2/2 建议按条件直接沿用，排除组 1/2，差 50 个百分点（相当于 1 人）。按预注册的“确认后默认沿用、排除后先试再定”口径，状态与复用表述相符 3/4。四个回答都没有声称“用户已经确认”，也都限定了适用场景。排除一个猜测后，原始行动记录仍然存在，模型也可依据此次任务的客观要求给出同一建议。把一次“直接沿用”计为偏离预期，只说明这条状态反馈没有传递出预设的措辞差异。

**输入核对。** 两种干预均通过生产 `LocalCoreApi.reviseTag` 执行；可见态、修订号、来源与证据在输入文件的 `audit` 中。每个分支均含 10 条此前的本人原文，收到完全相同的下一轮问题以及 `interactive-profile-2` 系统提示，逐对比较仅 `profile` 字段有变化。h 在排除后仍有一条来自其他证据的近义高置信推测（支持分 75），确认后再增加这次的已确认判断（100）。v 的确认组有 1 条已确认判断（100），排除组为 0 条。这里测的是撤回一条带来源的判断对整条流程的影响，其他独立来源继续生效。

**实测范围。** 第一轮回执来自前次正式实验的 raw_profile 组。将原封不动的回答交给当前解析、引文守门与记忆写入流程重放。第二轮经原生业务流按全部历史生成四份请求。Codex CLI 用各自独立的空目录读取实际消息，模型 `gpt-6.2-sol`，低推理档位，关闭工具。执行者先在乱序的题目和答复上写入判分与回答摘要，再关联动作。未做第二人复评。CLI 报告输入 55,124 tokens（其中缓存 43,520），输出 872 tokens，计数包含宿主指令。历史只有两个人，评分只用于诊断反馈传递，不能外推人群效果。[冻结指纹与第一次读者索引](results/manifest.json) · [匿名判分与原句](results/blind-grades.json)

## 复查

从仓库根目录运行以下命令，只验证已存回答并重建配对成绩。

```powershell
python -B test/interactive_profile_benchmark/review-feedback/score.py
```

在单独 checkout 中复跑时，保留原存档作比较，使用空的本实验 results 和 `.build/review-feedback`。先按主实验方式生成 Android v2 的 debug 类快照，再执行以下命令。前两条只在本地运行，最后一条实际调用模型。重跑输出需另外盲评，不能套用本轮的答案摘要。

```powershell
python -B test/interactive_profile_benchmark/review-feedback/run.py build --snapshot .build/interactive-profile-benchmark-v2/classes/debug
python -B test/interactive_profile_benchmark/review-feedback/run.py freeze
python -B test/interactive_profile_benchmark/review-feedback/run.py answer
```

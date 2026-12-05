# 材料、标签与偏好

当前 Android 互动画像算法固定为 `interactive-profile-4`。从[跨记录推断](cross-record-inference.md)查阅提示词、引文校验、权重及核实条件，从[当前 benchmark](../../test/interactive_profile_benchmark/README.md)复核同版八人两轮的结果。版本锁将 Android 源码、两轮输入输出和评分材料对应起来。[固定清单](../../test/interactive_profile_benchmark/current.json)

一条记录保存后就可以阅读、搜索和编辑。接入模型时，叠石先回应原话，再在本机核对人物、主题和标签依据。使用本机模式时直接整理。主题用于检索，个人偏好还需要具体经历、适用条件和用户反馈。

| 对象 | 使用方式 | 在哪里核对 |
| --- | --- | --- |
| 记录与来源 | 保存用户输入。每次回查引文都要定位到具体的来源版本。 | [本地记事本](../frontend/android-record-flow.md) · [业务接口](../backend/core-api-contract.md) |
| 语义标签 | 记忆阶段按词表识别主题，结合模型提供的候选与引句去重。每个标签保留原词、来源版本和算法版本。 | [笔记主题与人物提取](../../lib/algorithm/CaptureMetadata.kt) · [标签设计](../frontend/information-architecture.md#一条记录里有什么) |
| 事件与证据 | 场景提取器从原话中识别经历者、条件和评价。引文保存来源编号、版本与字符区间。 | [提取器](../../lib/algorithm/RuleEventExtractor.kt) |
| 偏好与建议 | 更新阶段合并重复经历，结合用户修订和适用条件形成偏好候选。排序器比较本次可选项，并记录使用了哪些依据。 | [偏好更新](../../lib/algorithm/PreferenceUpdater.kt) · [候选排序](../../lib/algorithm/CandidateRanker.kt) |

例如，写下「和 @小林 一起复习」，记忆阶段会标出人物「小林」和主题「学习」，主题的依据为原文中的「复习」。

Android 每一轮都会尝试从选择、沟通、协作方式和情境中提取可核实的画像。短历史随笔记一同进入回应模型，已经确认或达到阈值的判断作为带条件的先验。单次间接信号可以落成候选。饮食推荐继续用六道菜检验预算、条件和排序。[沿用的证据权重与第二版设计](interactive-profile.md) · [场景排序](dinner-ranking.md)

跨场景研究原型按人和来源版本回放学习、出行、饮食、工作与运动笔记。可逐条核对自述、独立经历、条件例外和撤回，再比较同一任务收到的全量原文与记忆上下文。[一手资料调研](agent-memory-research.md) · [规则、阈值与演算](notebook-memory-rules.md) · [离线 benchmark](../../test/memory_benchmark/README.md)

## 笔记怎样得到回应

相关记录匹配优先考虑用户确认过的共同主题，其次考虑明确提到的人物、共同主题和反复出现的词组。同分时优先最近的记录。排除过的标签与引文退出匹配。[本地匹配](../../lib/algorithm/RelatedNoteIndex.kt)

回应模型将本次选择与较早的具体经历联系起来，提出可在新场景中检验的解释。本地分别核对本次及历史引文、来源版本与主体，记录判断仍待核实。每个已接入的模型都从本机得到同一套材料，包括本轮笔记、长期条件，以及算法选出的历史、可复用画像和近期有两处依据的待核实线索。命名模型独立接收首条笔记，为对话拟一个单行名称。[跨记录推断的规则与前后对照](cross-record-inference.md)

上下文按 Unicode 码点计数。主题项使用原词，画像项允许使用原话里没有的概念，必须指回当前来源中的完整原句。用户可以核实、排除或自行填写判断、维度、作用条件与原话。[系统提示与上下文](../../lib/algorithm/NotebookIntelligence.kt) · [回应写入](../../lib/service/NoteResponder.kt)

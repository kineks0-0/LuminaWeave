# LuminaWeave 技术架构

[技术选型](#技术选型) · [整体架构](#整体架构) · [会话与分支](#会话与分支) · [提示词与模型调用](#提示词与模型调用) · [插件系统](#插件系统) · [酒馆兼容](#酒馆兼容) · [性能优化](#性能优化)

Android 和桌面端从各自的启动模块进入 [LuminaApp](../app/shared/src/App.kt)，共享 Compose 界面和会话逻辑。以一条消息为例，界面负责接收输入和展示回复，会话负责选择分支、组织上下文和处理流式输出，数据层负责请求模型和保存记录。

## 技术选型

| 技术 | 在项目中的用途 |
| --- | --- |
| Kotlin Multiplatform、Compose Multiplatform | 共享会话逻辑、界面和状态管理，分别接入 Android 与桌面端的平台能力。 |
| Room、SQLite | 保存会话、分支、资料库和插件配置。 |
| Koog、Ktor | 调用兼容 OpenAI Chat Completions 或 Responses 协议的模型服务。 |
| Kotensor | 使用本地分词资源计算模型输入的 Token 数。 |
| QuickJS、Android WebView | QuickJS 执行插件回调和非浏览器脚本，WebView 负责网页布局和交互。 |

依赖及平台差异见[共享模块配置](../app/shared/module.yaml)。构建、签名和测试步骤见[客户端工程](../app/README.md)。

## 整体架构

```mermaid
flowchart TD
    Android["Android"] --> UI["LuminaApp · Compose 界面"]
    Desktop["Desktop JVM"] --> UI
    UI --> State["AppState · 应用状态"]
    State --> Plugins["DeveloperPlugins · 插件管理"]
    State --> Chat["Conversation · 会话与分支"]
    Chat --> Prompt["PromptPlan · 提示词编排"]
    Chat -->|ChatClient| Remote["ChatCompletions · 模型请求"]
    Chat -->|ConversationStore| Local["ChatStore · Room 存储"]
```

[AppState](../app/shared/src/app/AppState.kt) 管理资料库、会话列表和插件。新建或恢复会话时，它把模型客户端和存储接口传给会话。这样，[Conversation](../app/shared/src/domain/chat/Conversation.kt) 可以独立处理分支和回复，无需直接操作数据库或依赖具体界面。

平台差异集中在 [Android 源集](../app/shared/src@android) 和 [JVM 源集](../app/shared/src@jvm)。例如，两端共用消息列表，Android 额外使用 [WebView](../app/shared/src@android/ui/plugins/web/WebPanel.android.kt) 显示酒馆网页。

## 会话与分支

**同一段对话可以多次分叉，每条分支都能继续展开。** 回看历史消息时，原有剧情保持不变。从历史位置发送新消息时，`Conversation.fork` 创建一条新分支，原分支仍可随时切回。

下图展示同一段对话如何分成五条路径。每个节点代表一条消息，数字表示对话轮次，字母区分同一轮的不同选择。例如，用户输入 2A 和 2B 都接在第 1 轮模型回复之后。

```mermaid
flowchart TD
    U1["用户输入 1"] --> R1["模型回复 1"]
    R1 --> U2A["用户输入 2A"]
    R1 --> U2B["用户输入 2B"]
    U2A --> R2A["模型回复 2A"]
    U2B --> R2B["模型回复 2B"]
    R2A --> U3A["用户输入 3A"]
    R2A --> U3B["用户输入 3B"]
    R2B --> U3C["用户输入 3C"]
    R2B --> U3D["用户输入 3D"]
    U3A --> R3A["模型回复 3A"]
    U3B --> R3B["模型回复 3B"]
    U3C --> R3C["模型回复 3C"]
    U3D --> R3D["模型回复 3D"]
    R3D --> U4A["用户输入 4A"]
    R3D --> U4B["用户输入 4B"]
    U4A --> R4A["模型回复 4A"]
    U4B --> R4B["模型回复 4B"]
```

### 分支如何共享历史

以图中最后两条路径为例，它们共享第 1、2B、3D 轮的全部消息，从第 4 轮用户输入开始分叉。若回到「模型回复 2B」查看历史，此时只能看到第 1 轮和第 2B 轮。

新分支沿用截至分叉点的消息、身份切换和已有摘要。每个 [Branch](../app/shared/src/domain/chat/Branch.kt) 独立维护自己的消息路径、草稿和记忆摘要。

### 消息树的存储与还原

从数据结构看，消息之间的父子关系构成**有向无环图（DAG）**。每条 [ChatMessage](../app/shared/src/domain/chat/ChatMessage.kt) 最多有一个父节点，可以有多个子节点，因此路径可以分叉，但无法重新汇合到同一节点。每个根节点对应一棵消息树，多个独立的根节点构成森林。

- **存储**　[RoomConversationStore](../app/shared/src/data/local/conversation/RoomConversationStore.kt) 实现了 [ConversationStore](../app/shared/src/domain/chat/ConversationStore.kt) 接口。在[数据库](../app/shared/src/data/local/database/ChatEntities.kt)中， `MessageRow.parent` 记录父消息 ID，`BranchRow.tip` 记录分支末尾的消息 ID。共享消息只存一份。
- **还原**　[ConversationHistory](../app/shared/src/data/local/conversation/ConversationHistory.kt) 从分支末尾沿 `parentId` 回溯，遇到 `0` 时停止，再反转消息列表，得到从根节点到分支末尾的完整路径。
- **展示**　[BranchTree](../app/shared/src/domain/chat/BranchTree.kt) 按消息 ID 合并各条路径中的共享节点，生成分支总览。图中的第 1 轮对话虽然出现在五条路径里，界面上只显示一次。

## 提示词与模型调用

LuminaWeave 把提示词组合分成两个步骤。**组件决定产生哪些内容，编排决定这些内容在模型请求中的位置。** 因此，世界书可以读取聊天历史来匹配关键词，同时把命中的条目放在历史消息之前。

### 从一次世界书命中看组合结果

沿用上图，假设第 1 轮已经结束，用户准备发送「用户输入 2A」。只有「模型回复 1」包含关键词 K，命中世界书条目 A。

下表展示**第 2 轮发送前的提示词组合**。本例按顺序启用世界书、聊天历史和本轮输入三个组件。

| 顺序 | 消息角色 | 消息内容 | 来源 |
| --- | --- | --- | --- |
| 1 | `system` | 世界书条目 A | 模型回复 1 中的关键词 K |
| 2 | `user` | 用户输入 1 | 聊天历史 |
| 3 | `assistant` | 模型回复 1 | 聊天历史 |
| 4 | `user` | 用户输入 2A | 本轮输入 |

模型生成「模型回复 2A」后，第 2 轮才完成。下一轮组合时，输入 2A 和回复 2A 都属于聊天历史。

下表比较三种调整。移除历史输出和缩短扫描范围都会减少发给模型的消息，但只有后者会改变本例的世界书匹配结果。

| 操作 | 世界书结果 | 模型收到的历史消息 |
| --- | --- | --- |
| 把聊天历史移到世界书之前 | 条目 A 排在模型回复 1 之后 | 用户输入 1 → 模型回复 1 |
| 匹配后移除历史输出（`omitHistory = true`） | 扫描时仍能读到关键词 K，保留条目 A | 无 |
| 不提供历史作为输入（`recent = 0`） | 只扫描用户输入 2A，未命中条目 A | 无 |

相关行为见[组合测试](../app/shared/test@jvm/domain/prompt/PromptCompositionTest.kt)和[预览测试](../app/shared/test@jvm/app/prompt/PromptPreviewTest.kt)。

### 组合的确定性、扩展与缓存

**相同输入产生相同的消息列表。** 对内置组件而言，输入包括预设与组件顺序、分支历史、摘要、变量、世界书触发状态和本轮草稿等。即使涉及随机选择，[酒馆预设宏](../app/shared/src/domain/prompt/V2BetaMacros.kt)和[世界书匹配](../app/shared/src/domain/prompt/WorldBookComponent.kt)也会根据会话或消息 ID 固定随机种子，让同一轮的预览、预算检查和发送得到一致的结果。模型生成的回复仍可能不同。

**扩展可以按需复用主聊天上下文。** 记忆压缩可以在已发送的主聊天请求快照后追加指令，尽量保留原请求的前缀。插件可以从当前主组合派生请求，自定义历史范围、组件顺序、局部世界书和正则规则，也可以从空组合开始编排。各项任务都能单独定义输出要求，无需修改主聊天预设。

**稳定的前缀有利于服务端缓存。** 编排预设时，可以把固定指令和角色设定放在前面，把频繁变化的内容放在后面。例如，如果两次请求只在末尾的用户输入 2A 和 2B 上有差异，前三条消息就能保持一致。如果输入 2B 额外触发了插在历史之前的世界书条目，两次请求的公共前缀就会缩短。

客户端复用组件结果可以减少本地计算。服务端能否复用前缀，还取决于模型服务的缓存规则及缓存是否仍然有效，参见 [OpenAI 提示词缓存说明](https://developers.openai.com/api/docs/guides/prompt-caching)。

### 从预设到消息列表

[提示词预设](../app/shared/src/domain/prompt/PromptPreset.kt)保存各项任务的编排。可复用的文本片段通过 `PromptText.id` 共享正文，修改正文会影响引用它的编排。每个[提示词块](../app/shared/src/domain/prompt/PromptBlock.kt)单独记录启停状态、消息角色和注入深度，块在列表中的位置决定默认顺序。

```mermaid
flowchart TD
    Preset["PromptSettings · 主聊天预设"] --> Steps["PromptStep · 已启用的编排步骤"]
    Chat["当前分支、身份、资料库与草稿"] --> Input["PromptInput · 本轮输入数据"]
    Steps --> Plan["PromptPlan · 组合计划"]
    Input --> Plan
    Plan --> Eval["evaluate · 逐个计算组件"]
    Eval --> Output["result · 排列、合并与注入"]
    Output --> Parts["PromptPart 列表"]
    Parts --> Preview["预览与来源定位"]
    Parts --> Budget["预算检查与模型请求"]
    Budget --> Reply["模型回复 · 追加到发起请求的分支"]
```

1. **准备输入**　[Conversation.promptPlan](../app/shared/src/domain/chat/Conversation.kt) 取当前分支在浏览位置可用的摘要，剔除已被摘要覆盖的原文，再按预设限制历史条数。[PromptInput](../app/shared/src/domain/prompt/PromptComponent.kt) 汇集这段历史、角色、身份、世界书、正则规则和本轮输入。重新生成时，若路径末尾的用户消息已作为本轮输入，就从历史中移除，避免发送两次。
2. **计算组件**　[PromptPlan.evaluate](../app/shared/src/domain/prompt/PromptBuilder.kt) 创建一次组合。[聊天组件](../app/shared/src/domain/prompt/ChatComponents.kt)分别读取同一份输入，各自输出零条或多条消息。前面组件生成的设定不会自动成为后续组件的聊天历史。同一个组件实例在一次组合中只计算一次。
3. **排列输出**　[PromptComposition.result](../app/shared/src/domain/prompt/PromptComposition.kt) 按步骤取出组件结果，处理分组、合并和注入。例如，角色设定与用户身份连续输出时，两段文字合成一条系统消息，预览仍能分别定位来源。
4. **生成消息列表**　每个 `PromptPart` 都区分消息角色 `role` 和内容用途 `purpose`。自定义指令即使以 `user` 身份发送，也不会因此被当作聊天历史参与压缩。模型客户端读取角色和正文，来源、用途和调试记录留在本地。

[酒馆预设导入器](../app/shared/src/data/local/exchange/TavernPreset.kt)将能识别的标记映射到内置组件，把普通文本转换为可编辑的提示词块。导入后的预设沿用同一套组合流程。[酒馆文本宏](../app/shared/src/domain/prompt/V2BetaMacros.kt)按启用顺序展开，片段之间可以传递本次组合内的临时变量。

### 世界书如何匹配与注入

[世界书组件](../app/shared/src/domain/prompt/WorldBookComponent.kt)从本轮输入开始，向前扫描近期消息。默认扫描原文，启用 `prompt.scanAfterRegex` 的会话插件可让主聊天改用提示词正则处理后的文本。条目还受触发条件、冷却、互斥组和世界书 Token 预算限制。开启递归扫描时，已命中的条目可以触发其他条目。

同一轮匹配的结果可以放到不同位置。调整位置时，无需为每个位置重新扫描世界书。

| 放置方式 | 规则 |
| --- | --- |
| 预设分组 | 「角色设定前」「角色设定后」「默认」三个 `BookGroup` 引用同一个世界书组件，各自取出对应条目。 |
| 按深度注入 | 从最终输出的对话末尾计数，只计算历史和本轮输入。深度 0 紧跟最新对话，深度 1 插在最新对话之前。末尾的固定指令不计入深度。 |
| 指定占位符 | 在固定文本中写入 `{{outlet::港口}}`，组合时用目标为「港口」的条目正文替换该标记。 |

### 如何扩展主组合

会话插件可以通过 `LocalPrompt` 向主聊天提供场景和回复格式，由预设决定放置位置。这样切换剧情阅读界面时，角色卡和共享预设的原文保持不变。

需要单独调用模型时，先看任务要沿用哪一份上下文。

| 方式 | 发送前的提示词组合 | 适用场景 |
| --- | --- | --- |
| 复用已发送的请求快照 | 适用的快照片段 → 压缩指令 | 内置记忆压缩需要总结之前实际发送的对话。 |
| 从当前主组合派生 | 主聊天组件 → 地名录 → 地图指令 → 查询 | 地图插件需要同时参考聊天里的船期和插件提供的坐标。 |
| 从空组合开始 | 地名录 → 地图指令 → 查询 | 只查坐标，无需向模型提供角色设定和对话历史。 |

目前插件 SDK 通过 [PluginPlan](../app/shared/src/app/plugins/request/PluginRequests.kt) 提供后两种方式。[港城地图](../app/samples/harbor-map/main.js)在派生模式下使用 `base: "chat"`，用 `recent: 5` 限制历史范围，在 `type: "base"` 处展开主组合。切换到 `base: "empty"` 后，插件可以沿用同一份地名录和查询指令，独立构造请求。

派生时，宿主从展开的主组合中移除原有的回复格式和本轮输入，让插件自行指定输出要求，并在末尾追加一次查询。插件可以在主组合前后插入文本或局部世界书，也可以用 `regex_scripts` 为本次请求追加正则规则。

`PromptComposition.derive` 只沿用标记为 `Derivation.Reuse` 的同一组件实例的结果，例如角色设定和身份。历史、世界书和本轮输入按派生后的数据重新计算。原组合保持不变，其他插件请求不会继承地图插件追加的内容。

### 记忆压缩与输入预测

同一份预设还分别维护记忆压缩、空框预测和输入后预测的指令。记忆压缩可以引用已发送的请求，输入预测则从近期对话和草稿构造新请求。

- **消息正文**　[MessageContext](../app/shared/src/domain/chat/MessageContext.kt) 按当前分支的可见路径计算正则深度。主聊天保留可发送的完整历史。辅助任务和记忆整理可在过滤后精简扩展内容。[单条摘要](../app/shared/src/domain/summary/MessageSummaries.kt)由授权插件显式申请，普通读取只使用匹配当前正文的结果。
- **记忆压缩**　[ConversationMemory](../app/shared/src/domain/summary/ConversationMemory.kt) 默认追加阶段摘要，超过预算时合并早期阶段。开启快照复用时，核对分支、预设、服务、模型、摘要版本和可发送正文。[SummaryTask](../app/shared/src/domain/summary/SummaryTask.kt) 在预算内复用相符的快照片段，也可按原文分批生成。相邻原文只供参考，不计入新增范围。
- **溯源与重压**　[SummaryHistory](../app/shared/src/domain/summary/SummaryHistory.kt) 依据阅读位置、正文过滤结果和实际版本依赖选取摘要。重压预览和执行共用同一份计划。[SummaryBatch](../app/shared/src/domain/summary/SummaryBatch.kt) 将阶段及其依赖结果一次写回原分支。手动生成的完整概述只供回看。
- **输入预测**　[InputPrediction](../app/shared/src/domain/chat/InputPrediction.kt) 将启用的预测指令与近期对话、用户草稿组合。空框预测生成下一句回复，输入后预测只补全草稿后续内容。

### 预览、预算与发送

[发送前预览](../app/shared/src/ui/chat/panels/prompt/PromptPreview.kt)和普通发送共用当前草稿的组合结果。开启开发者模式后，在预览中点「调试」即可查看 `PromptTrace` 记录的命中、跳过和正则替换原因。排查开头的例子时，可以从世界书条目 A 追溯到「模型回复 1」中的关键词 K。

发送前，[TokenBudget](../app/shared/src/domain/llm/TokenBudget.kt) 优先使用对应模型的分词资源，资源不可用时按文本估算。[ContextBudget](../app/shared/src/domain/summary/ContextBudget.kt) 根据模型输入上限、历史条数和近期原文保留设置计算压缩范围。若摘要在发送前更新，会话会重新组合消息并复核预算。最终仍超出上限时，本轮请求不会发出。

会话通过 [ChatClient.stream](../app/shared/src/domain/llm/ChatClient.kt) 请求模型。[ChatCompletions](../app/shared/src/data/remote/ChatCompletions.kt) 在请求体发出后通知会话保存 `RequestSnapshot`，供「上次请求」查看。返回的正文逐段追加到发起请求的分支，生成结束后保存回复和关联的插件数据。

## 插件系统

> 插件系统仍处于早期探索阶段，插件形态和 API 都可能调整。本文介绍当前实现，开发时可对照[插件 SDK](../app/samples/README.md) 和 [TypeScript 类型声明](../app/samples/lumina.d.ts)。

插件可以组合多种能力。例如，「剧情阅读」既能为主聊天补充回复格式，也能把模型返回的选项显示为按钮。用户点选后，应用将选项填入草稿。

### 原生插件

[原生 SDK](../app/plugin-sdk/README.md) 将 Kotlin 与 Compose 接口独立为 KMP 库。内置插件只依赖公开接口和所需的库。[宿主](../app/shared/src/app/plugins/NativeHost.kt)提供会话上下文，管理模型调用、缓存和持久化。原生与 JS 插件共用原来的开关和会话界面选择。

长期记忆的[操作记录](../app/shared/src/data/local/plugin/NativeStore.kt)按会话、消息 ID 和正文版本保存，随会话备份。重启后首次读取时，[MemoryLog](../app/shared/src/app/plugins/memory/MemoryLog.kt)按当前路径上的消息位置和节点内写入顺序重放。每个会话只在内存中保留一份快照。已有操作仍是当前路径的完整前缀时，只重放新增操作。共同节点的迟到结果对所有经过该版本的分支生效。目录、表格和背包按同一位置取值。场所、物品和事件共用长期记忆的更新设置。已映射 MVU 时，[背包](../app/shared/src/app/plugins/memory/Inventory.kt)从变量清单取值。

[场景召回](../app/shared/src/app/plugins/memory/SceneMemory.kt)先查询本地记录，沿用聊天辅助已有的查询词。用户查看「此地往事」只读取该场所的事件行。主聊天可以用剩余预算补充被合并的阶段细节。复用请求快照时排除召回内容和主聊天的格式要求。

### JS 插件与宿主的协作

插件在 `manifest.json` 中声明作用范围、所需能力和入口脚本。宿主负责管理插件、调用脚本，并将返回结果应用到当前界面或会话。

```mermaid
flowchart TD
    Package["内置资源或外部 ZIP"] --> Manager["DeveloperPlugins · 安装与启停"]
    Manager --> Host["宿主 · 检查能力与会话状态"]
    Event["界面渲染、消息事件或用户操作"] --> Host
    Host -->|传入本次操作的数据| Script["QuickJS · 执行插件回调"]
    Script -->|返回结果| Host
    Host --> View["渲染界面与处理交互"]
    Host --> Message["保存消息扩展"]
    Host --> Request["组合提示词与请求模型"]
```

### 扩展能力

| 扩展方向 | 插件可以做什么 | 入口或能力声明 |
| --- | --- | --- |
| 界面 | 为首页、单条回复或会话内容区提供布局 | `views`、`onRender` |
| 交互 | 从首页打开角色，或将选项填入会话的空草稿 | `openRole`、`fillDraft` |
| 消息事件 | 监听消息编辑，为变更的消息更新标题 | `message.edited`、`onMessageEdited` |
| 提示词 | 补充主聊天的场景与回复格式，或编排单独的请求 | `prompt.compose`、`onCompose` |
| 模型调用 | 经用户确认发送插件请求，处理本次回答 | `model.request`、`onResult` |
| 扩展数据 | 将标题或结构化选项随消息保存，供插件后续读取 | `extension.write` |

### 插件生命周期

1. **安装与试运行**　[PluginArchive](../app/shared/src/data/local/plugin/PluginArchive.kt) 读取清单和脚本。[DeveloperPlugins](../app/shared/src/app/plugins/DeveloperPlugins.kt) 用示例数据试运行外部插件声明的入口，通过后才保存。新安装的外部插件默认关闭。
2. **启用与会话选择**　应用级插件可通过 `onActivate` 响应启动。会话插件须先全局启用，之后优先采用当前会话的开关设置，未单独设置时沿用插件默认值。启用插件后，用户还可以选择它提供的界面。
3. **停用与更新**　停用时，宿主取消插件任务并移除监听。同 ID 更新会保留原有开关和会话选择，已启用的插件会重新启动。
4. **卸载**　卸载外部插件时，宿主清除安装记录和关联的会话设置。内置插件可以停用。

### 运行环境与权限

普通插件每次调用 [runScript](../app/shared/src/app/plugins/PluginScript.kt) 都会创建独立的 QuickJS 环境，执行结束后释放。当前内存上限为 16 MiB，脚本求值限时 1 秒，异步等待上限为 2 秒。跨次调用需要保留的消息数据应写入插件自己的扩展字段。

宿主根据[能力声明](../app/shared/src/domain/plugin/PluginPackage.kt)和当前操作提供数据。例如，`message.edited` 允许接收编辑事件，读取消息正文还需要 `message.read`。插件可通过 `host.hasPermission` 查询能力是否可用。

界面插件通过 [PluginLayout](../app/shared/src/domain/plugin/PluginView.kt) 返回组件树和动作列表。首页和会话内容区还可附带离线 HTML。网页脚本与 QuickJS 回调分开执行，两种界面共用同一份动作列表。用户点选后，[宿主](../app/shared/src/app/plugins/ViewActions.kt) 会核对分支、消息版本和当前选中的插件，避免旧页面的操作写入新会话。

### 与提示词系统的协作

**参与主聊天**　用户选中插件界面后，插件声明的场景和回复格式通过 `LocalPrompt` 进入当前会话。预设决定场景的位置，回复格式要求固定在末尾。插件也可以单独声明 `prompt.scanAfterRegex`，让世界书扫描经过正则处理的消息，无需提供界面。

**单独请求模型**　[PluginRequests](../app/shared/src/app/plugins/request/PluginRequests.kt) 将请求分为预览和发送两个阶段。插件通过 `onCompose` 从空组合开始编排，或在声明 `message.read` 后从当前主组合派生。用户确认发送时，宿主检查 `model.request`、分支、模型和提示词内容。若预览已失效，用户需要重新预览。组合规则见[如何扩展主组合](#如何扩展主组合)。

### 扩展示例

[剧情阅读](../app/plugins/galgame/src/Galgame.kt)使用 Compose 展示对白和行动选项。宿主按当轮声明编译格式要求。[ReplyEnvelope](../app/shared/src/domain/chat/ReplyEnvelope.kt) 流式分离原回复和各插件的 JSON 数据，旧 JS 插件的正文仍由 [StructuredReply](../app/shared/src/domain/chat/StructuredReply.kt) 处理。正常完成后选项写入原消息扩展，点选后填入草稿。

#### 其他插件示例

- [角色书架](../app/plugins/role-shelf/src/RoleShelf.kt)按需显示封面，点击封面打开对应角色。
- [时间线](../app/samples/timeline-session/main.js)订阅会话和编辑事件，为消息维护标题。
- [港城地图](../app/samples/harbor-map/main.js)用局部世界书演示独立请求和派生请求。
- [酒馆兼容](#酒馆兼容)由内置适配包和宿主共同实现，涉及网页识别、脚本运行和变量同步。

## 酒馆兼容

> 酒馆兼容仍在持续完善中，当前优先支持角色卡、预设及常用扩展的实际运行需求，尚未覆盖 SillyTavern 及其扩展的全部功能。

### 兼容架构

LuminaWeave 在导入时把角色卡、世界书和预设转换为应用自己的数据结构。进入会话后，宿主负责维护消息和分支，[内置酒馆插件](../app/shared/composeResources/files/plugins/luminaweave.tavern)负责识别网页、提供酒馆助手接口和处理 MVU 变量。

```mermaid
flowchart TD
    Files["角色卡、世界书与预设"] --> Import["原生数据适配"]
    Import --> Library["资料库与提示词预设"]
    Library --> Chat["会话与当前分支"]
    Chat -->|显示文本| Pages["网页识别"]
    Chat -->|分支快照与事件| Worker["角色脚本与 MVU"]
    Pages --> Text["Compose 正文"]
    Pages --> Web["Android WebView"]
    Web <-->|酒馆助手| Session["TavernSession"]
    Worker <-->|变量与事件| Session
    Session -->|校验并写回| Chat
```

### 数据与预设兼容

| 酒馆资源 | 导入与使用方式 |
| --- | --- |
| [角色卡](../app/shared/src/data/local/exchange/CharacterCards.kt) | 从 PNG 或 JSON 读取 V2、V3 角色资料、开场白、示例对话和随卡世界书。保留原始 JSON，进入启用酒馆兼容的会话后再读取角色脚本。 |
| [世界书](../app/shared/src/data/local/exchange/WorldBookJson.kt) | 将独立导入和角色卡附带的条目交给同一套[匹配与注入规则](#世界书如何匹配与注入)处理。角色世界书中的 `[initvar]` 条目还可提供 MVU 初始值。 |
| [提示词预设](../app/shared/src/data/local/exchange/TavernPreset.kt) | 将可识别的标记映射到内置组件，按预设顺序还原文本片段、消息角色和注入深度，参与[主聊天组合](#从预设到消息列表)。 |
| [正则脚本](../app/shared/src/domain/regex/RegexScript.kt)与[宏](../app/shared/src/domain/plugin/tavern/TavernMacros.kt) | 按规则处理模型输入或界面显示文本。宏可以读取当前路径上的变量，同一条消息的显示效果和发给模型的内容可以不同。 |

### 前端卡与网页渲染

一条模型回复可以同时包含正文和多段 HTML。变量替换和显示正则处理完成后，[TavernFrontend](../app/shared/src/app/plugins/tavern/TavernFrontend.kt) 调用插件的 `onTavernPages`，获取每段网页在显示文本中的起止位置和 HTML。

[TavernMessage](../app/shared/src/ui/chat/components/message/TavernMessage.kt) 按原顺序交替展示正文和网页。例如，消息包含「正文 1 → HTML → 正文 2」时，两段正文由 Compose 绘制，中间的网页由 Android WebView 渲染。页面离屏后的处理见 [WebView 与前端卡优化](#webview-与前端卡优化)。

### 酒馆助手与脚本运行环境

宿主根据[角色脚本使用的接口和依赖](../app/shared/src/domain/plugin/tavern/TavernScripts.kt)选择运行环境。

| 环境 | 职责 |
| --- | --- |
| [QuickJS](../app/shared/src/app/plugins/tavern/TavernWorker.kt) | 执行非浏览器角色脚本，处理生成事件、变量更新和校验。 |
| [Android WebView](../app/shared/src/ui/plugins/TavernScripts.kt) | 运行需要 DOM 等浏览器能力的角色脚本。前端卡内的网页脚本也在 WebView 中运行。 |

[TavernRuntime](../app/shared/src/app/plugins/tavern/TavernRuntime.kt) 监听当前分支的生成事件和会话快照。需要执行非浏览器脚本或计算 MVU 状态时，它会启动 `TavernWorker`。同一脚本会话连续处理事件，切换脚本会话时释放旧环境。

网页自身的交互和读写会话数据走不同路径。以[示例角色卡](../app/samples/tavern-page.json)为例，翻页由网页自行处理。填写草稿则需要[酒馆助手](../app/samples/README.md#酒馆助手)向 [TavernSession](../app/shared/src/app/plugins/tavern/TavernSession.kt) 提交操作。宿主检查当前分支、来源消息和正文版本，确认草稿为空后才填入内容。用户决定是否发送。

[酒馆适配包](../app/plugins/tavern/README.md)的运行时、事件总线、脚本宏、Slash 与 STscript、异步通信、独立生成、SillyTavern Context、消息、变量、世界书、MVU、资料读取和提示词注入使用 TypeScript。[网页提取](../app/plugins/tavern/src/pages.ts)和[酒馆助手](../app/plugins/tavern/src/helper.ts)随入口编译到 `main.js`，清单单独加载 `mvu.js`。QuickJS 和 WebView 共用[运行时](../app/plugins/tavern/src/runtime.ts)，按快照到达顺序等待异步钩子，卸载时清理监听和待处理请求。

用户点击按钮后，`generate` 和 `generateRaw` 将带编号的请求交给 [TavernRequests](../app/shared/src/app/plugins/tavern/TavernRequests.kt)。宿主检查会话、授权、模型和输入预算，调用当前聊天模型。等待期间 QuickJS 可继续处理事件。流式片段和结果按编号返回发起环境，脚本自行决定如何使用结果。释放运行环境时一并取消请求。

### MVU 变量管理

**分叉前共享历史，分叉后分别计算变量。** MVU 将每条消息视为一个楼层。回看某一层时，只重放当前路径上截至该层的更新。

#### 变量如何随分支变化

假设 `stat_data.power` 初始值为 10。用户发送第 1 条消息后，模型回复 A 将它减 3。用户对同一次输入重新生成回复，得到另一条分支上的回复 B，将它减 1。

```mermaid
flowchart TD
    Initial["初始状态 · power = 10"] --> Input["用户输入 1 · power = 10"]
    Input -->|首次生成| A["模型回复 1A · 减 3"]
    Input -->|重新生成| B["模型回复 1B · 减 1"]
    A --> StateA["分支 A · power = 7"]
    B --> StateB["分支 B · power = 9"]
```

两条回复都从分叉点的 10 开始计算。切换到分支 A 时读到 7，切换到分支 B 时读到 9。回看「用户输入 1」时，两条路径都还没有应用回复中的更新，因此读到 10。

如果把回复 1A 中的更新改为减 2，重新计算后分支 A 的值为 8，分支 B 仍为 9。若编辑的是分叉前的共享消息，经过该消息的分支都会以更新后的历史为基础重算。相关用例见 [MVU 分支与消息编辑测试](../app/shared/test@jvm/app/plugins/mvu/TavernMvuTest.kt)。

#### 初始化、重放与校验

开启酒馆兼容会联动启用 MVU，也可以单独启用 MVU。无后台角色脚本时使用 [Kotlin 引擎](../app/plugins/mvu/src/MvuEngine.kt)。启用非浏览器角色脚本后，QuickJS 通过 [replay.ts](../app/plugins/tavern/src/replay.ts) 逐层重放，由 [mvu.ts](../app/plugins/tavern/src/mvu.ts) 处理更新命令、事件和 Zod 校验。两个引擎和网页共用宿主提供的[解析器](../app/plugins/mvu/typescript/syntax.ts)和[变量操作](../app/plugins/mvu/typescript/operations.ts)。重放输入和历史楼层不变时只处理新增楼层，网页直接读取宿主准备好的结果。两种路径共用楼层状态和面板。

1. **初始化**　宿主从角色世界书读取标题包含 `[initvar]` 的条目。引擎也可以读取开场白中的 `<initvar>`，生成初始的 `stat_data`。
2. **重放更新**　引擎沿当前路径处理模型回复中的 `<UpdateVariable>`，支持旧版命令和 JSON Patch。例如，图中回复 1A 的更新可以写成 `<UpdateVariable>_.add('power', -3);</UpdateVariable>`。用户输入和已标记为停止生成的回复中的更新指令会被跳过。
3. **校验变更**　角色脚本可通过 `registerMvuSchema` 注册 Zod 校验规则。网页提交的楼层变量未通过校验时，宿主保留原值。支持范围见 [Zod 兼容测试](../app/shared/test@jvm/app/plugins/mvu/TavernZodTest.kt)。
4. **定位状态**　每条分支持有自己的 [TavernFrames](../app/shared/src/domain/plugin/tavern/TavernVariables.kt)，按消息 ID 和正文版本定位楼层状态。没有变更的楼层可以沿用上一层的值。编辑消息后，新的正文版本会参与后续重放。

#### 变量作用域

上图描述的是楼层变量。网页对聊天和楼层变量的修改记录在当前分支的可见路径末端，回看更早的消息时不会提前生效。全局、角色、预设和脚本变量则按各自的作用域保存，切换分支不会自动回滚这些共享数据。

### 兼容范围与限制

- **平台**　内嵌网页和依赖浏览器环境的角色脚本需要 Android WebView。桌面端主要用于开发调试。
- **接口**　目前支持部分 TavernHelper 接口和 MVU 脚本。依赖未适配接口或其他酒馆扩展的角色卡可能只能运行部分功能。
- **网页权限**　[网页联网和访问对话](guide/tavern.md#酒馆网页权限)分别控制。外部资源加载失败时可检查联网权限。网页能显示但无法读取对话时可检查对话访问权限。
- **聊天记录**　当前支持导入 LuminaWeave JSON 和 FurryBar TXT，SillyTavern 聊天记录导入仍在开发中。

## 性能优化

从打开会话到回看消息，应用按阶段加载数据，复用已经完成的计算。文本排版、网页识别和 WebView 各自管理缓存。回看时，即使网页已经释放，消息仍可沿用之前的高度和快照。

### 启动与按需加载

[StorageWriter](../app/shared/src/data/local/database/StorageWriter.kt) 打开数据库后先读取显示设置。[AppState.restore](../app/shared/src/app/AppState.kt) 应用这些设置时，酒馆网页适配包也在并行加载。界面可以先按用户的外观设置显示，再等待资料库和会话恢复。

正常启动时，应用优先恢复首个会话的消息路径。其他会话先读取预览和分支信息，打开时再加载历史。启用酒馆兼容的会话还会预读当前路径上的消息，供角色脚本和变量重放使用。

[分词资源](../app/shared/src/domain/llm/Tokenizers.kt)按需下载，实际计数时才加载对应的分词器。切换资源或累计处理的文本达到上限后，下次计数会重新创建实例，限制单个实例积累的词片缓存。

### 数据存储与内存管理

| 数据 | 加载与释放方式 |
| --- | --- |
| 草稿与消息 | [后台写入队列](../app/shared/src/data/local/database/StorageWriter.kt)按操作顺序把草稿、发送和流式回复写入 Room，避免较早的写入覆盖后续内容。 |
| 历史正文 | [ConversationHistory](../app/shared/src/data/local/conversation/ConversationHistory.kt) 将长对话的消息正文分页加载。向前浏览时预读较早的页面，切换会话时释放原会话已加载的正文页。 |
| 共享历史 | 多条[分支](#会话与分支)通过消息 ID 引用共同的历史，分叉时无需把已有正文重复写入数据库。 |
| 头像与封面 | [Coil 图片加载器](../app/shared/src/data/local/library/LibraryImages.kt)按显示尺寸加载图片。同一图片的并发请求排队复用解码结果，不同图片可以并行解码。原图由资料库保存，加载器不再额外建立磁盘缓存。 |

### 长消息与渲染缓存

[MessageItem](../app/shared/src/ui/chat/components/message/MessageItem.kt) 根据消息状态和内容选择渲染方式。下图展示默认消息界面处理一条回复的过程。只有启用酒馆兼容且可能包含 HTML 的完整模型回复才需要识别网页。

```mermaid
flowchart TD
    Raw["原始消息"] --> Display["变量展开与显示正则"]
    Display --> State{"正在生成？"}
    State -->|是| Stream["流式显示"]
    State -->|否| Pages{"识别到网页片段？"}
    Pages -->|是| Mixed["正文与 WebView 混合排版"]
    Pages -->|否| Format{"包含 Markdown？"}
    Format -->|是| Markdown["解析 Markdown · 长文分块排版"]
    Format -->|否| Plain["普通文本 · 长文分段绘制"]
```

[RenderCache](../app/shared/src/ui/render/RenderCache.kt) 将正则处理、网页识别、Markdown 检测与解析、排版尺寸分别缓存。各阶段独立限制条目数和容量，超出限制时优先淘汰最近最少使用的结果。

- **复用计算**　相同输入同时请求网页识别或 Markdown 解析时，后续请求等待已有任务。任务失败时不缓存失败结果。
- **复用布局**　[长文本](../app/shared/src/ui/render/LongMessage.kt)按换行分段，先测量各段尺寸以确定占用空间，绘制时跳过不可见段落。宽度或文字样式变化后，按新条件获取排版尺寸。
- **持久化缓存**　[RenderStore](../app/shared/src/data/local/render/RenderStore.kt) 可持久化长消息的显示处理结果和网页识别结果。读取时核对该阶段的输入，写入时核对消息版本。例如，修改适配脚本后，即使正文相同，也要重新识别网页。
- **尺寸占位**　[正文尺寸](../app/shared/src/ui/render/MessageHeight.kt)和 Android 内嵌网页的[混排高度](../app/shared/src/app/plugins/render/TavernPageSizes.kt)共用消息渲染缓存的 `height` 阶段。显示文本、排版参数和气泡内可用宽度匹配时，网页识别和 Markdown 排版期间按正文上次的实测宽高占位。内嵌网页铺满可用宽度，混排回复合并保存整条回复与各页的高度，动画期间记录目标高度。复用混排记录时还会核对分支、正文版本和适配脚本。识别前按整条回复占位，识别后按各页高度布局，正文片段排版完成后再更新总高度。关闭或清理网页快照不影响这些记录。

### 流式输出与滚动跟随

**平滑输出控制文字出现的速度。** 模型返回的分片大小和间隔不固定。开启[平滑输出](../app/shared/src/ui/chat/components/message/StreamingAnimation.kt)后，界面逐帧显示已收到的文字。积压文字越多，显示速度越快。已完成的段落在换行处固定，渐显和光标动画集中在末段。

**滚动跟随控制阅读位置。** [Transcript](../app/shared/src/ui/chat/components/Transcript.kt) 在用户向上回看时暂停自动跟随，滚回底部附近或点击回到底部按钮后恢复。跟随期间有三种策略。

| 策略 | 如何跟随新增内容 |
| --- | --- |
| 逐帧跟随 | 根据距底部的距离计算滚动速度，逐帧缩小间距。 |
| 消息高度动画 | 让消息自身逐帧增高，列表在重新测量时对齐底部。 |
| 无回弹弹簧 | 根据剩余距离和当前速度调整滚动步长，接近底部时减速。 |

生成结束时，网页识别或 Markdown 排版可能尚未完成。界面会暂时保留流式正文，待最终内容就绪后再切换，减少消息高度突变引起的跳动。

### WebView 与前端卡优化

[Android 网页容器](../app/shared/src@android/ui/plugins/web/WebPanel.android.kt)分别管理网页内容和 WebView 实例。保留完整页面可以直接恢复交互，复用空闲实例可以省去创建控件的开销，但仍需加载新内容。

```mermaid
flowchart TD
    Need["需要显示前端卡"] --> Match{"有匹配的离屏页面？"}
    Match -->|有| Live["显示可交互页面"]
    Match -->|无| Acquire["取空闲实例、预热实例或新建"]
    Acquire --> Load["加载网页"]
    Load --> Live
    Live -->|滚出可见区域| Idle["保留离屏页面 · 暂停或继续运行"]
    Idle -->|再次可见且内容匹配| Live
    Idle -->|超出保留数量| Reuse{"允许复用且有空位？"}
    Reuse -->|是| Reset["加载空白页并清理历史"]
    Reset -->|供后续页面使用| Acquire
    Reuse -->|否| Release["释放 WebView"]
```

- **首次显示**　开启预热后，应用在聊天首帧完成后异步启动 WebView 引擎。预先创建多少个实例由设置单独控制。分帧创建和限制并发加载数量可以减少多张卡片同时加载时的资源竞争。
- **离屏保留**　「普通保留数量」限制缓存中的普通离屏页面数，「离屏继续运行」限制其中可继续运行的页面数。其余保留页面会暂停。单独保留的最后一条消息网页不占普通名额。
- **实例复用**　同一会话的缓存最多保留一个重置后的空闲实例。重置完成前，实例不会分配给另一条消息。消息编辑后，旧版本的页面失效。
- **快照恢复**　启用[网页快照](../app/shared/src/app/plugins/render/WebFrames.kt)后，内嵌网页首次显示并完成布局时保存快照，回收时更新。页面已释放时可先按记录的高度显示静态画面。根据设置，网页可以在可见时、停留一段时间后或点击时恢复。静态快照本身无法交互。

「酒馆兼容 → 网页性能」提供[节能、平衡、高性能和极致预设](../app/shared/src/domain/plugin/web/WebPreferences.kt)。频繁回看相同卡片时，增加离屏保留数量可以减少重载。内存紧张时，可减少保留数量。若只需回看画面，可以保留快照并按需恢复网页。

### 性能监测与调试

在 Android 的「设置 → 开发者选项」中开启「开发者模式」和「显示网页性能信息」，将悬浮窗切换为「详细」。[性能监测面板](../app/shared/src@android/ui/plugins/web/WebMonitor.android.kt)同时显示帧率、慢帧占比、进程内存和各处理阶段的统计。

| 现象 | 建议观察的指标 |
| --- | --- |
| 回看长消息时卡顿 | 对比首次打开和再次回看的正则处理、Markdown 解析耗时与缓存命中次数，检查长文分段测量耗时。 |
| 前端卡恢复较慢 | 对比页面缓存命中、实例复用和快照命中次数，结合网页加载提交与首次可绘制耗时判断是否发生重载。 |
| 离屏后资源占用仍高 | 查看离屏运行与暂停的页面数量，在同一会话中调整保留数量，对比进程内存和 CPU 占用。 |

[返回项目首页](../README.md) · [快速运行](../app/README.md#快速运行) · [测试](../app/README.md#测试) · [酒馆网页权限](guide/tavern.md#酒馆网页权限)

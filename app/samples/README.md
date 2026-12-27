# LuminaWeave 插件 SDK 1

使用 Kotlin 和 Compose 开发随应用编译的插件，参阅[原生插件 SDK](../plugin-sdk/README.md)。

## 插件开发概述

插件可以监听消息事件、自定义界面、参与提示词编排，也可以单独调用模型。普通插件用 JavaScript 编写，通过宿主提供的 `host` 注册回调。

> 插件形态和 API 仍在探索中。开发时可参考当前的 [TypeScript 类型声明](lumina.d.ts)和[插件架构](../../docs/architecture.md#插件系统)。

[快速开始](#快速开始) · [插件结构](#插件结构) · [接口与能力](#接口与能力) · [示例插件](#示例插件) · [酒馆兼容](#酒馆兼容)

## 快速开始

### 第一个插件

「校对一句话」只将校对指令和用户输入的句子发送给模型，不读取聊天历史。在空目录中创建以下两个文件。

`manifest.json`

```json
{
  "id": "example.proofread",
  "name": "校对一句话",
  "version": "1.0.0",
  "sdk": 1,
  "entry": "main.js",
  "scope": "session",
  "requests": { "check": "预览校对" },
  "declarations": [
    { "name": "prompt.compose", "purpose": "将查询内容和校对要求组成请求。" },
    { "name": "model.request", "purpose": "点击发送后使用当前聊天模型校对，可能计费。" }
  ]
}
```

`main.js`

```js
host.onCompose(() => ({
  base: "empty",
  components: [{ type: "text", title: "校对要求", text: "只改错别字，直接返回修正后的句子。" }]
}))
host.onResult(({ text }) => text.trim())
```

### 打包与试用

在这两个文件所在的目录运行打包命令。

```sh
zip -j proofread.zip manifest.json main.js
```

1. 在「资料库 → 我的插件」中安装 `proofread.zip` 并启用，无需开启开发者模式。
2. 打开「会话选项 → 会话插件」，启用「校对一句话」。
3. 输入待校对的句子，点击「预览校对」。预览中应只有一条系统指令和一条用户输入。
4. 点击「发送插件请求」才会调用当前聊天模型，可能产生费用。关闭面板后结果会清除。

## 插件结构

ZIP 根目录只放 `manifest.json` 和清单声明的 JavaScript 文件。安装包上限为 3 MiB，清单上限为 64 KiB，脚本总上限为 2 MiB。

| 清单字段 | 用途 |
| --- | --- |
| `id`、`name`、`version`、`sdk` | 插件标识、显示名称、版本和 SDK 版本。外部插件使用自己的 ID，不能覆盖内置插件。 |
| `modules`、`entry` | 按顺序加载可选的前置脚本，最后执行入口脚本。 |
| `scope` | 选择应用级 `application`、会话级 `session` 或两者兼有的 `both`。 |
| `declarations` | 声明需要的能力及用途。 |
| `sessionEvents`、`views`、`prompt`、`requests` | 按需配置会话事件、界面、主聊天提示词和插件请求入口。 |

### 安装与调试

只安装可信来源的插件。确认安装后，应用使用固定样例试运行脚本。新装插件默认停用，同 ID 更新保留开关和会话选择。启用后可直接使用已声明且应用支持的能力，无需逐项授权。`host.hasPermission` 可查询某项能力是否可用。每次脚本执行限时 1 秒，异步等待上限 2 秒，QuickJS 内存限制 16 MiB。

在「设置 → 开发者选项」开启开发者模式，进入「日志查看器」按插件名、消息编号或级别筛选日志。关闭开发者模式会清空日志。可用 `console.log`、`console.warn` 和 `console.error` 调试，请勿记录凭据或完整聊天内容。

## 接口与能力

### 接口与边界

| 注册入口 | 作用范围与数据 | 示例 |
| --- | --- | --- |
| `onActivate` | 应用级启动回调。脚本每次调用均在独立的 QuickJS 环境执行，不能依赖跨次全局变量。 | `scope` 取 `application` 或 `both` |
| `onSession`、`onMessageEdited` | 声明 `message.edited` 后订阅。用 `sessionEvents` 选择启动、打开或手动刷新。只可请求当前待更新节点，读取正文需 `message.read`，保存自身标题需 `extension.write`。 | [时间线](timeline-session/main.js) |
| `onRender` | 首页凭 `role.list` 使用角色 ID、显示名和封面引用。单条回复和会话内容区凭 `message.read` 获得一条正文、版本及有效的自身扩展。 | [JS 界面类型](lumina.d.ts) |
| `prompt` 与 `onRender` | 选为会话界面并声明 `prompt.compose` 后，预设可插入场景和格式。结构化格式需 `extension.write`。正文后附 `<lw-data>{"choices":["甲","乙"]}</lw-data>`，有效扩展以 JSON 字符串传给界面。 | [JS 界面类型](lumina.d.ts) |
| `prompt.scanAfterRegex` | 在会话中启用并声明 `prompt.compose` 后，主聊天世界书按提示词正则处理后的消息扫描。无需声明界面或读取正文，局部书目仍使用原文。 | `"prompt": {"scanAfterRegex": true}` |
| `onCompose`、`onResult` | 用 `requests` 声明按钮。`prompt.compose` 允许组合，派生另需 `message.read`，显式发送另需 `model.request`。结果回调只接收入口 ID 与本次回答。 | [港城地图](harbor-map/main.js) |

### 读取会话与记忆

声明 `message.read` 后，在有会话上下文的回调中用 `host.readMessages({recent: 6})` 读取最近消息。默认 `stage: "compact"`。本地回调也能选 `raw` 原文、`expanded` 变量展开、`display` 显示正文和 `prompt` 提示词正文。发起模型任务的回调只允许 `prompt` 和 `compact`。从主聊天派生的请求默认用 `prompt`，可在 `base: "chat"` 旁指定 `stage: "compact"`。

- `host.readMessages({recent: 6, summaries: true})` 复用已有单条摘要，缺少时返回精简正文。看 `summarized` 判断是否有摘要。读取不产生请求。
- 需要显式补齐时，同时声明 `message.read`、`reply.completed` 和 `summary.generate`，在 `onReplyCompleted` 中调用 `host.requestSummaries({recent: 6})`。宿主在回调结束后分批补齐缺项，后续回调可读取。启用插件即授权这项能力，请在声明中写明触发条件和费用。
- 声明 `memory.read` 后，`host.readMemoryTable({table: "event", where: {place: "M2"}})` 返回当前分支与位置下关联场所 M2 的事件。表格不可用时返回 `null`。可用 `at` 指定截至第几条消息。按行 ID 和列 ID 读取，预置表有 `place`、`event`、`item`。
- 清单的 `compact` 只处理以本插件 ID 为语言名的 Markdown 围栏。例如 `"compact": {"mode": "replace", "text": "地图已更新"}`。用 `omit` 省略，用 `keep` 保留。不会改写原消息、界面显示和主聊天历史。

### 判断任务

会话插件声明 `reply.completed` 和 `model.decide` 后，可在 `onReplyCompleted` 中用 `host.decide` 提交任务。启用后可自动发送并计费，读取正文另需 `message.read`。安装试运行只检查任务，不发送请求。

`mode` 默认 `auto`，优先判别模型，必要时在总时限内最多转交一次 LLM。也可指定 `decision` 或 `llm`。只在 `state` 中提供任务所需的数据。自动降级可能将内容交给两家服务。

`questions` 按问题 ID 组织。每题包含 `instructions` 和 `type`。是非题 `noul` 返回布尔值，单选题 `choice` 的 `criteria` 将选项键映射到说明，返回选中的键。评分题 `score` 的 `criteria` 是从低到高的 2 至 10 个等级说明，结果从 0 开始，可为小数。

[抵达王城示例](arrival/main.js)在每次回复后判断一行人是否已经进城。完整的权限声明见 [manifest.json](arrival/manifest.json)。

`host.decide` 返回任务 ID。结果回调在新的脚本环境执行，通过 `taskId` 和 `messageId` 关联请求。成功时返回实际来源 `source` 和 `answers`，判别模型的肯定概率见 `probabilities`。示例保存标题需要 `extension.write`，会更新该插件在本条消息上的扩展。

### 回复配图

会话插件声明 `reply.completed` 订阅正常完成的回复，声明 `image.generate` 后可以提交生图任务。读取回复正文另需 `message.read`。每次生图可能计费，请在能力声明中写清触发条件和次数。单个插件每次回复最多提交 8 张，所有插件共用 16 张的回复额度。

```js
host.onReplyCompleted(({ text, referenceIds }) => {
  const prompt = text?.match(/<image>([\s\S]*?)<\/image>/i)?.[1].trim()
  if (prompt) host.generateImage({ prompt, referenceIds })
})
host.onImageResult(({ taskId, error }) => {
  if (error) console.warn(taskId, error)
})
```

`generateImage` 返回任务 ID，宿主在脚本返回后执行请求，成功后将图片挂到原回复。底图 `sourceImageId` 和参考图只能取自本次事件的 `referenceIds`。生图服务配置、密钥和参考图文件由宿主管理。回调字段见 [SDK 类型定义](lumina.d.ts)。

### 消息渲染节点

在会话插件清单中声明 `message.read` 和节点，在入口脚本中按同一 ID 注册。节点只修改显示副本，不改变消息原文和模型输入。

```json
"renderNodes": [
  { "id": "time", "stage": "afterRegex", "priority": 10, "cache": "memory" }
]
```

```js
host.registerRenderNode({
  id: "time",
  render(input, context) {
    return context.fromUser ? null : input.replaceAll("[时间]", "时刻")
  }
})
```

`afterRegex` 处理显示正则后的整条消息。`afterParse` 处理识别出的每个网页，`pageIndex` 从 0 开始。没有网页时处理整条正文，`pageIndex` 为 null。同一阶段按 `priority` 从小到大运行，默认 0，同值按插件和节点 ID 排序。返回字符串替换显示内容，返回 null 或执行失败时沿用上游结果。普通节点生成的网页不授予角色脚本权限。

`cache` 默认 `memory`，可选 `persistent` 或 `none`。输入、分支、消息版本或插件变化会使缓存失效。仅 `afterParse` 可声明 `"update": "incremental"`，接收上游面板变化。酒馆适配包的 `script-panel` 优先级为 100，后续增量节点可用 110。增量回调只处理当前面板，适合轻量、无副作用的转换。

### 界面与交互

`views` 可声明 `home`、`reply`、`chat`。以 `body` 提供原生组件树，返回 `null` 可跳过渲染。首页与会话内容区可附加离线 HTML。Web 页面用 `lumina://action/0` 引用当前布局的第一个动作。首页可打开角色，回复和会话可在声明 `draft.fill` 后填入空草稿。模型文本应按纯文本展示。

主脚本使用 QuickJS。Web 页面内的 JS 与主脚本分开运行。桌面端 使用原生布局。编辑事件目前只支持标题扩展。一个插件在每条消息上共用一份扩展，需要独立保存时间线和结构化对白时使用不同插件 ID。

### 提示词与模型请求

`base: "chat"` 可用一次 `{ type: "base" }` 展开主组合并去除原回复格式，用 `recent` 限制历史。`base: "empty"` 仅使用插件声明的组件。宿主在末尾追加查询一次，发送前核对插件状态、能力、模型、分支、预算和预览内容。

在 `onCompose` 返回值中加入 `regex_scripts`，按列表顺序处理本次组合。作用位置 1、2、5、6 分别对应用户输入、角色回复、世界书、思考标签。局部 `worldBook` 的主关键词支持 `/dock/i`，条目可用 `use_regex: false` 强制字面匹配，或用 `matchWholeWords: true` 限制整词。独立请求不继承全局、预设或角色正则，派生请求在这些规则之后执行插件规则。

## 示例插件

| 示例 | 适合了解 |
| --- | --- |
| [剧情时间线](timeline/) | 监听消息编辑，提取首行并保存标题。 |
| [会话时间线](timeline-session/) | 在启用或手动刷新时补齐待更新的标题。 |
| [Kotlin/JS 时间线](timeline-kotlin/) | 用 Kotlin 声明宿主接口。打包前需将源码编译为 `main.js`。 |
| [抵达王城](arrival/) | 在回复完成后异步判断剧情事件，命中时写入消息扩展。 |
| [港城地图](harbor-map/) | 通过局部世界书对比独立请求与派生请求。 |
| [角色书架 · Kotlin](../plugins/role-shelf/src/RoleShelf.kt) | 用角色列表构建首页，点击封面打开角色。 |
| [剧情阅读 · Kotlin](../plugins/galgame/src/Galgame.kt) | 组合提示词、结构化回复与交互按钮。 |

三个时间线示例共用 `example.timeline`，安装另一版本会更新同一插件。角色书架和剧情阅读随应用提供，默认关闭。启用后，可在角色书架详情中选择「设为应用首页」，或在「会话插件」中选择剧情阅读的显示方式。停用后保留配置。

## 酒馆兼容

### 酒馆网页适配包

[内置酒馆兼容](../shared/composeResources/files/plugins/luminaweave.tavern)按运行时、酒馆助手、MVU 与网页识别分层组织，可在 `app/` 目录运行 `./scripts/pack-plugins.sh` 按清单打包成 ZIP，从「我的插件」更新。仅这个内置插件允许更新网页适配脚本。保留清单中的 ID、名称和权限，修改版本号。只声明 `message.read` 的旧包仍可识别网页。安装时会试运行示例，更新失败继续使用原版。点插件名称可从底部抽屉调整全局开关和网页设置，或恢复内置版。开关对所有会话生效，剧情变量仍按会话和分支保存。

`host.onTavernPages` 接收当前回复经过变量和显示正则处理后的字符串，按出现顺序返回 `{start, end, html}` 数组。起止位置使用 JavaScript 字符串索引，包含起点、不包含终点。页面之间的正文由应用显示。例如输入`出发。<div>船票</div>抵达。`应返回一个覆盖整个 div 的片段。

### 酒馆助手

Android 在酒馆网页的脚本前加载随应用提供的 jQuery、Lodash、js-yaml（同时提供 `YAML.parse`/`YAML.stringify`）、fast-json-patch、Zod（`z`/`Zod`）、Tailwind CSS 与轻量 `toastr`。内置适配包在网页片段的 `helper` 中提供初始化函数源码，参数为当前分支快照、页面所在消息的内部 ID 和动作回调，返回接收后续快照的函数。助手需要 `message.read`、`extension.write` 和 `draft.fill`。开启「限制酒馆网页访问对话」会关闭助手，jQuery 仍能离线使用。

网页可通过 `TavernHelper` 或同名全局函数调用以下接口。

- `initializeGlobal(name, value)` 发布当前网页的对象，`waitGlobalInitialized(name)` 可在发布前或发布后调用。`Mvu.getMvuData`、`Mvu.replaceMvuData` 和 `Mvu.getCurrentMvuData`、`Mvu.replaceCurrentMvuData` 直接使用现有聊天与楼层变量。网页可通过 `Mvu.events.VARIABLE_UPDATE_ENDED` 监听楼层数据更新。
- `errorCatched(fn)` 包装同步或异步回调，向网页控制台记录异常并继续抛出原错误。开启开发者模式后可在日志查看器查看。
- `getChatMessages` 支持从 0 开始的楼层号、负数、区间和角色筛选。`getCurrentMessageId` 返回网页所在楼层，`getLastMessageId` 返回当前路径最后一层。`SillyTavern` 直接展开并同时通过 `getContext()` 提供名字、消息、变量、扩展设置和事件。另提供版本查询、角色/人设/世界书读取与 `builtin` 辅助接口。
- `getVariables`、`replaceVariables`、`updateVariablesWith`、`insertOrAssignVariables`、`insertVariables` 和 `deleteVariable` 支持多作用域深合并与路径删除。聊天变量可用 `{{getvar::名称}}` 读入后续提示词。`eventOn`、`eventOnce` 和 `eventOnButton` 可订阅 `tavern_events`、`iframe_events` 与按钮事件。
- 楼层变量省略 `message_id` 或指定 `latest` 时读取末条可见消息，写入末楼。网页读写自身楼层时传入 `getCurrentMessageId()`。`getAllVariables()` 在网页中叠加截至该楼层的变量，角色脚本中合并全局、角色、脚本和聊天变量。
- `getScriptButtons`、`replaceScriptButtons`、`updateScriptButtonsWith`、`appendInexistentScriptButtons` 管理当前脚本按钮。`eventOnButton` 按脚本 ID 隔离同名按钮。QuickJS 脚本的按钮显示在「会话插件」，网页脚本的按钮显示在脚本面板。
- `eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => …)` 可在发送前修改 `request.messages` 中的角色和文本。宿主等待回调完成，再核算输入。消息、生成和流式事件仅作通知。
- `triggerSlash('/setinput …')` 或通过 `#send_textarea` 与 `#send_but` 填写空草稿。`triggerSlash('/send …')` 和单条用户 `createChatMessages` 只追加消息，`triggerSlash('/trigger')` 单独请求生成。组合指令 `/send … | /trigger` 等价于下例中的连续调用。

```js
eventOnButton('出航', async () => {
  await createChatMessages([{role: 'user', message: '出航'}])
  await triggerSlash('/trigger')
})
```

内置适配包 1.21.0 支持按角色授权运行内嵌脚本。以下功能需要配套的应用版本。

- 导入时默认关闭脚本。允许后，脚本可在当前会话响应事件，自动改写或发送消息、请求生成。普通消息网页仍需点击。生成可能产生费用。
- Android 角色脚本可用 `initializeGlobal` 和 `waitGlobalInitialized` 共享带方法的对象。消息网页使用独立窗口，跨窗口通信请用事件和可序列化数据。
- `getScriptTrees({type:'character'})` 和 `getScriptTrees({type:'preset'})` 分别读取已启用的角色和预设脚本目录。脚本可用 `updateScriptTreesWith`、`replaceScriptTrees` 或 `replaceScriptInfo` 修改配置。导出时遵循脚本的 `export_with` 设置。
- `retrieveDisplayedMessage(0).text('启程')` 替换开场白的显示文本，`refreshOneMessage(0)` 恢复显示。其他接口和限制见[兼容性矩阵](../../docs/tavern-compatibility.md)。

内置适配包 1.19.0 需要宿主接口 4。

- Android 消息网页和角色脚本可从内置库导入 jQuery、Lodash、Zod、js-yaml、JSON5、jsonrepair 和 JSON Patch 的常用接口。应用保留 importmap 中的自定义地址。「网页依赖」控制对应的离线模块。
- `generate` 和 `generateRaw` 也会等待角色脚本的 `CHAT_COMPLETION_SETTINGS_READY` 回调。常驻提示词只注入一次，宿主按最终消息核算预算。并发生成各自接收对应的消息和流式片段。

内置适配包 1.18.0 与配套应用一起更新了网页、模块和独立生成。

- 页面提取保留脚本模板和样式字符串中的 HTML。Android 开启「网页依赖 → Vue 3」后，可离线使用 `import {createApp} from 'vue'`，也支持通过 importmap 引用 unpkg 的 Vue 3 浏览器构建。
- QuickJS 使用内置库解析 Lodash、Zod、js-yaml、YAML、JSON5、jsonrepair 和 fast-json-patch 的常用模块导入。脚本指定的版本号不会触发下载。
- `generate` 和 `generateRaw` 可通过 `overrides` 临时替换角色描述、性格、场景、示例对话、人设、世界书前后段和历史。传入 `chat_history: {prompts: []}` 可清空本次请求的历史。通过 `custom_api.max_tokens` 可调低本次输出上限。服务和模型必须与当前会话一致。

内置适配包 1.17.0 补齐了 `Mvu.setMvuVariable` 的联动更新。路径不存在时返回 `false`。传入 `{reason:'休息'}` 会在状态栏的显示和差量中记录原因。需要继续派发 `SINGLE_VARIABLE_UPDATED` 时显式传入 `is_recursive:true`，避免同一个监听器反复触发。通过 `Mvu.replaceCurrentMvuData` 回写楼层时，派生的 `display_data` 和 `delta_data` 不随变量存档。

内置适配包 1.16.0 与配套应用一起更新了脚本生命周期和 MVU 重放。

- QuickJS 的 `DOMContentLoaded` 和 `load` 回调保留注册脚本的身份。加载失败的脚本会移除自己的事件监听器。页面卸载或切换会话后，尚未完成的独立生成会拒绝对应的 Promise。
- 原有楼层和重放输入不变时，追加消息只处理新增楼层。更新块里的 `{{messageId}}` 按所在楼层展开，`{{get_message_variable::stat_data.power}}` 读取该层更新前的值。

内置适配包 1.15.0 更新了消息、变量和世界书接口。

- 通过 `setChatMessages([{message_id:0, swipe_id:1}])` 切换开场白后，页面可立即用 `getChatMessages(0, {include_swipes:true})` 读取选择。候选回复分别保留正文、变量和附加信息。实际分支以宿主返回的快照为准。
- `getVariables({type:'extension', extension_id:'map'})` 与 `SillyTavern.extensionSettings.map` 共用当前角色的扩展设置。聊天变量中的对象和数组可按索引更新。异步的 `updateVariablesWith` 和 `updateWorldbookWith` 在会话切换后拒绝向新会话写入。
- 旧版 `getLorebookEntries` 支持按字段筛选。编辑关联世界书时，分组、组内优先级和权重、大小写与整词匹配设置可随当前分支保存。完整读写需要配套的应用版本。

内置适配包 1.14.0 支持常用 STscript。卡片脚本可通过 `triggerSlash` 运行命令。

```js
const tickets = await triggerSlash(`
  /let total 0 |
  /times 3 {: /add total 2 | /var key=total :} |
  /if left=total rule=gte right=6 else={: /pass 票数不足 :} {: /pass 已备{{var::total}}张票 :}
`)
```

- 用 `|` 传递结果，`{{pipe}}` 读取上一步输出。用双引号或 `\|` 保留正文中的竖线。`/let` 声明局部变量或闭包，`/var` 读取或修改变量，`/run` 执行闭包。
- 支持 `/test`、`/if`、`/times`、`/while`、`/break`、`/return` 和 `/abort`。循环索引 `{{timesIndex}}` 从 0 开始。支持基本算术、`/messages` 读取楼层，以及 `/len`、`/upper`、`/lower` 等文本处理。
- `/gen` 使用会话编排，`/genraw` 以指定文本为输入。两者都通过独立生成返回管道结果，沿用当前环境的授权和计费规则。
- `triggerSlash` 遇到未支持的命令会抛出异常，执行 `/abort` 返回 `undefined`。需要区分错误和主动中止时，可用 `SillyTavern.executeSlashCommandsWithOptions(text, {handleExecutionErrors:true})` 查看 `pipe`、`isAborted` 和 `isError`。
- `substitudeMacros` 支持嵌套宏。通过 `SillyTavern.registerMacro` 注册命名宏，通过 `registerMacroLike` 注册正则替换。自定义宏只在当前脚本运行环境生效。
- `eventMakeFirst`、`eventMakeLast` 调整顺序，订阅返回的 `stop()` 可取消监听。`eventClearAll()` 只清理调用脚本的监听。`await eventEmit(...)` 等待本地回调完成，跨页面事件通过宿主异步送达。QuickJS 向网页转发需要配套的应用版本。

内置适配包 1.13.0 增加以下会话接口，完整功能需要宿主接口 3。

- `getCharacter`、`getCharData`、`RawCharacter`、`getPersona` 和 `getPreset` 读取当前会话的资料。名称和 ID 列表仅列出当前选择。角色头像 ID 不代表可访问的图片地址。
- 通过 `getScriptInfo` 和 `getAllEnabledScriptButtons` 查看脚本说明和可见按钮。正则可按来源读取，并通过 `formatAsTavernRegexedString` 处理文本。
- `SillyTavern.getContext()` 可读角色字段、当前模型名称和容量。修改 `chatMetadata` 后用 `saveMetadata()` 保存，修改已有楼层后用 `saveChat()` 保存。增删消息使用消息接口。扩展设置按角色保存。Token 数量按文本估算。
- `rotateChatMessages(begin, middle, end)` 交换相邻的两个楼层区间。修改已有剧情和旋转楼层会创建分支。旧版 Lorebook 条目接口和 `loadWorldInfo` 使用当前分支已关联、已启用的世界书。
- 角色脚本可用 `injectPrompts`、`uninjectPrompts` 或 `setExtensionPrompt` 向聊天请求注入文本，支持深度、角色、异步过滤和单次注入。独立生成也接受 `injects`。注入不参与世界书扫描。消息网页中的注入仅用于该网页自己的独立请求。
- `generate('normal')` 触发主聊天回复，`generateQuietPrompt` 和 `generate('quiet')` 返回独立生成结果。`stopGeneration` 仅停止发起脚本的独立请求。消息网页写入正文和请求生成需点击。
- 暂不支持跨会话管理资料、酒馆服务器文件、扩展安装或完整酒馆页面 DOM。

内置适配包 1.12.0 增加独立文本生成。点击网页或脚本按钮时可以请求当前聊天模型，结果返回脚本，不追加聊天消息。每次请求都可能计费。详见[适配包构建与测试](../plugins/tavern/README.md)。

```js
eventOnButton('规划航线', async () => {
    const route = await generateRaw({
        generation_id: 'route',
        user_input: '从码头到灯塔',
        ordered_prompts: [{role: 'system', content: '用一句话描述航线。'}, 'user_input'],
        should_stream: true
    })
    console.log(route)
})
```

- `generate` 使用当前会话编排，`generateRaw` 按 `ordered_prompts` 排列文本消息和占位符，省略时使用 `placeholder_prompt_default_order`。未指定 `user_input` 位置时，输入跟在历史之后，没有历史则放在末尾。
- 支持 `user_input`、`max_chat_history`、`generation_id`、`should_stream` 和 `should_return_reasoning`。默认返回字符串，要求思考时返回 `{content, reasoning?}`。不支持切换服务、其他预设、图片、工具和结构化输出。
- 通过 `iframe_events` 监听请求、开始、累计或增量文本、思考和结束事件。用 `stopGenerationById(id)` 或 `stopAllGeneration()` 停止当前脚本环境的独立请求。停止或失败时 Promise 被拒绝。

内置适配包 1.11.0 支持以下操作。

- `createChatMessages`、`setChatMessages` 和 `deleteChatMessages` 支持批量操作。消息网页增删消息和修改正文需要点击授权，修改已有剧情会新建分支。候选回复只包含卡片提供的开场白或当前分支写入的候选项。
- `getWorldbook`、`replaceWorldbook`、`updateWorldbookWith`、`createWorldbookEntries` 和 `deleteWorldbookEntries` 只处理已关联、已启用的世界书。变更随分支存档，资料库原书保持不变。
- `triggerSlash('/setvar key=n 2 | /incvar n | /echo {{pipe}}')` 返回字符串 `3`。支持局部和全局变量命令、索引、管道，以及 `/send`、`/sendas`、`/sys`、`/setinput` 和 `/trigger`。其他未接入的命令会报错。

内置适配包 1.9.0 增加 `tavern.send`。普通消息网页发送和生成要求在当前会话点击按钮，加载、定时器和后台通知不能触发。生成请求可能计费。旧版只读包及仅声明读取、写入扩展和填草稿的适配包保留原权限。

内置适配包 1.10.0 使用随应用提供的 [MVU 解析器](../plugins/mvu/typescript/syntax.ts)。全局世界书与角色世界书中标题含 `[initvar]` 的条目提供初始 `stat_data`。同一本书内按条目顺序合并，数组整体替换。跨书的同名顶层字段以先加载的为准。开场白中的 `<initvar>` 覆盖主角色世界书的初值，仍可从其他书补充字段。

旧版命令以分号结束，例如 `_.add('金币', 2);`。独立的 `<JSONPatch>` 与 `<UpdateVariable>` 内的补丁均按原文顺序转换为命令。一次楼层更新触发一次 `mag_command_parsed`，监听器可以增删、修改或重排命令。普通 MVU 按命令触发 `mag_variable_updated`。注册 `registerMvuSchema` 后由 Zod 接管命令，逐条校验，保留根对象的扩展字段，不额外触发单变量事件。

[普通变量更新](../plugins/mvu/typescript/operations.ts)从 `$meta` 和 `$arrayMeta` 提取扩展、必填和模板规则。初值支持 `{{user}}`、`{{char}}`、`{{getvar::键}}` 和 YAML 合并键。数值参数支持纯数学表达式，日期增量的单位为毫秒。

正则替换模板中的 `<script>` 保留 `$$`，选择器 `$` 和 `$$` 可在同一页使用。`$1`、`$2` 等捕获组照常替换。

角色主世界书的 `[mvu_plot]` 和 `[mvu_update]` 标记启用[额外模型解析选项](../../docs/guide/tavern.md#使用额外模型解析变量)。支持聊天消息、工具调用、格式化输出和 v4 兼容格式，使用应用内已配置的聊天模型。自动解析默认关闭，重试和并发请求可能分别计费。

导入[雾港领航员](tavern-page.json)并启用酒馆兼容，点「登船」后，状态栏应显示目的地，并新增一条带航程的用户消息。草稿保持不变。

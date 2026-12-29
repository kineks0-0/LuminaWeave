# 酒馆兼容性矩阵

适用于内置酒馆适配包 `1.21.2`、宿主接口 `4`。使用旧版自定义包时，可在「资料库 → 我的插件 → 酒馆兼容」恢复内置版。先按[使用指南](guide/tavern.md)检查网页依赖和对话权限，再按卡片用到的接口查表。

## 按功能判断

「完整支持」只覆盖表中写明的操作。「部分支持」表示参数、数据或运行环境有限制。「暂不支持」表示没有相应能力。「待实测」表示尚无对应的 Android 真机验收结果。

| 场景 | 状态 | 行为与限制 |
| --- | --- | --- |
| 填入草稿、追加单条用户消息 | 完整支持 | `/setinput` 在已有草稿末尾另起一行追加，`/send` 只追加消息。两者都无需模型 |
| 追加消息并请求一次主聊天回复 | 完整支持 | 点击执行 `/send 内容 \| /trigger`，或先 `createChatMessages` 再 `/trigger`。未配置模型时保留用户消息并提示选择模型 |
| HTML 前端卡与离线模块 | 部分支持 | Android WebView 可用已启用的 Vue 3、jQuery、Lodash、Zod 等。仅识别受支持的模块名和 CDN 地址，版本号不会让应用下载对应版本 |
| 角色和预设脚本 | 部分支持 | QuickJS 运行无需浏览器的脚本，网页脚本使用 WebView。两者可用的模块和导出见 [TavernModules](../app/shared/src/domain/plugin/web/TavernModules.kt) |
| 安装第三方扩展、访问酒馆服务器文件或完整页面 DOM | 暂不支持 | 能导入内置模块不代表能安装原扩展。依赖扩展管理器、原生弹窗或完整消息 DOM 的操作无法直接运行 |
| Slash、STscript 与宏 | 部分支持 | 支持管道、局部变量、闭包、条件、循环和嵌套宏。未知命令抛错，`/abort` 主动中止。单次最多 10,000 步、64 层闭包 |
| 当前环境发布和等待对象 | 完整支持 | `initializeGlobal` 与 `waitGlobalInitialized` 可先发布或先等待，作用域限当前运行环境 |
| 事件与生命周期 | 部分支持 | `eventOn`、`eventOnce`、`eventOnButton` 按脚本管理。`await eventEmit` 等待本地监听器，跨页面异步送达。`eventClearAll` 只清理调用脚本 |
| MVU 初值、更新与重放 | 部分支持 | 支持 `[initvar]`、开场白覆盖、旧版命令和 `<JSONPatch>`。按分支恢复楼层变量，全局变量不回退。重放忽略 `copy`、`test`，仅 Zod 处理 `move` |
| 独立文本生成与流式事件 | 部分支持 | 使用当前会话模型。Android 已验证 Chat Completions 的两个并发请求，详见[真机记录](tavern-android-acceptance.md#实测记录) |
| 脚本切换服务、传入密钥、图片、工具或结构化输出 | 暂不支持 | 独立生成使用应用内模型配置，`custom_api.max_tokens` 可调低当次输出上限 |
| 其他远程服务或协议下的并发生成 | 待实测 | 分别复测请求修改、增量文本归属、停止与存档，不能从单个模型的结果推断 |

MVU 脚本可通过 `Mvu.getMvuData`、`Mvu.replaceMvuData` 读写变量。`Mvu.setMvuVariable` 遇到不存在的路径返回 `false`。使用 `registerMvuSchema` 后，Zod 按命令校验。`Mvu.replaceCurrentMvuData` 回写楼层时不保存派生的 `display_data` 和 `delta_data`。详见[变量更新与额外模型解析](guide/tavern.md#查看-mvu-变量)。

## 消息与生成

角色卡和预设的内嵌脚本默认开启。授权按角色和预设分别保存在本机，已启用脚本可通过事件自动修改、发送消息和请求模型。主聊天和独立生成都可能计费。普通消息网页仍需启用助手注入、允许访问对话并通过点击触发这些操作。

Android 上，使用 `initializeGlobal` 和 `waitGlobalInitialized` 共享对象的角色脚本在同一 WebView 的不同 iframe 中运行。对象中的方法可直接调用。消息网页有独立的 WebView，跨网页只能用事件传递可序列化数据。更换分支、角色或停用脚本后重新建立当前环境。

| 入口 | 模型输入 | 结果去向 |
| --- | --- | --- |
| `/trigger`、`SillyTavern.getContext().generate('normal')` | 当前聊天记录与提示词 | 回复写入聊天 |
| `/gen`、`TavernHelper.generate` | 按会话编排，可用 `overrides` 临时替换上下文 | 返回管道或调用脚本 |
| `/genraw`、`TavernHelper.generateRaw` | 指定输入，助手接口可传 `ordered_prompts` | 返回管道或调用脚本 |
| Context 的 `generate('quiet')`、`generateQuietPrompt` | 独立请求 | 返回调用脚本 |

主聊天与独立生成都依次触发 `CHAT_COMPLETION_PROMPT_READY`、`GENERATE_AFTER_DATA` 和 `CHAT_COMPLETION_SETTINGS_READY`。宿主先执行 QuickJS 角色脚本，再等待网页脚本，按修改后的消息核算输入。角色脚本常驻提示词只注入一次。消息网页的注入只用于该网页自己的独立请求。

并发调用时，为每个请求指定不同的 `generation_id`，用 `iframe_events.STREAM_TOKEN_RECEIVED_INCREMENTALLY` 的第二个参数归集片段。`stopGenerationById` 和 `stopAllGeneration` 只停止当前环境的独立生成。关闭对应网页或切换会话会取消未完成的独立请求，调用方应处理 Promise 拒绝。

## 预设脚本

从预设的 `extensions.tavern_helper` 读取 `scripts` 和 `variables`。同一运行环境先加载预设脚本，再加载角色卡脚本。遇到重复 ID 时，预设脚本使用带 `preset:` 前缀的运行时 ID，存储和导出仍使用原 ID。预设脚本变量和按钮按预设保存。切换预设会重建脚本环境和面板缓存键。

## 消息显示替换

内置适配包注册 `afterParse` 节点 `script-panel`，优先级为 100。Android 角色脚本修改静态面板时，适配包按页发布 HTML 和样式。正文或分段变化会触发整条消息重新解析。脚本替换不写回对话原文。

同一条消息可以同时包含独立网页和静态面板。角色脚本可操作其中的静态面板，独立网页仍在各自的 WebView 中运行。更新面板时保留原页码，跳过独立网页。

其他会话插件可通过 [Kotlin SDK](../app/plugin-sdk/README.md#消息渲染节点) 或 [JS SDK](../app/samples/README.md#消息渲染节点) 注册节点。要继续处理面板更新，使用大于 100 的优先级并开启增量更新。面板中新增的内容只支持静态标记，原样保留的控件可继续向角色脚本转发点击。

## 接口对照

按 JS-Slash-Runner `4.13.1` 的类型声明对照网页适配包。TavernHelper 有 **98 / 145** 个同名入口，SillyTavern Context 有 **49 / 114** 个同名字段。统计包含常量、类和占位字段，重载只算一次。同名数量不能换算成行为兼容率，事件和 MVU 等独立接口另见[接口说明与示例](../app/samples/README.md#酒馆助手)。

### TavernHelper

| 用途 | 同名入口 | 可用范围 |
| --- | --- | --- |
| 楼层与候选 | `getChatMessages`、`setChatMessages`、`createChatMessages`、`deleteChatMessages`、`rotateChatMessages` | 楼层从 0 开始，可用负数和区间。原样写回或只改楼层变量不会新建分支。单独修改开场白正文只影响本会话，保留后续对话和角色卡原文。修改其他历史消息或旋转楼层会建立分支。候选限开场白及当前分支写入的内容 |
| 变量 | `getVariables`、`replaceVariables`、`updateVariablesWith`、`insertOrAssignVariables`、`insertVariables`、`deleteVariable`、`registerVariableSchema` | 支持全局、聊天、楼层、角色、脚本、预设和扩展作用域。读写自身楼层时传 `getCurrentMessageId()`。`registerVariableSchema` 只登记模式，普通变量写入不会自动校验 |
| 角色 | `getCharacterNames`、`getCharacterIds`、`getCurrentCharacterName`、`getCurrentCharacterId`、`getCharacter`、`getCharData`、`RawCharacter` | 只读当前角色，不提供头像路径、其他会话历史或角色管理 |
| 人设 | `getPersonaNames`、`getPersonaIds`、`getCurrentPersonaName`、`getCurrentPersonaId`、`getPersona` | 只读当前人设 |
| 预设 | `getPresetNames`、`getLoadedPresetName`、`getPreset`、`isPresetNormalPrompt`、`isPresetSystemPrompt`、`isPresetPlaceholderPrompt` | 读取当前预设并判断提示词类型，不能切换或编辑预设 |
| 世界书 | `getWorldbookNames`、`getGlobalWorldbookNames`、`getCharWorldbookNames`、`getChatWorldbookName`、`getWorldbook`、`replaceWorldbook`、`updateWorldbookWith`、`createWorldbookEntries`、`deleteWorldbookEntries`、`getOrCreateChatWorldbook`、`rebindChatWorldbook` | 读取已关联且启用的书。条目变更随分支保存，资料库原书保持不变。角色脚本可为当前会话新建世界书或改绑到已关联的书 |
| 旧版 Lorebook | `getLorebookSettings`、`getLorebooks`、`getCharLorebooks`、`getCurrentCharPrimaryLorebook`、`getChatLorebook`、`setChatLorebook`、`getOrCreateChatLorebook` | 读取关联信息和设置，管理当前会话关联 |
| 旧版条目 | `getLorebookEntries`、`replaceLorebookEntries`、`updateLorebookEntriesWith`、`setLorebookEntries`、`createLorebookEntries`、`deleteLorebookEntries` | 与世界书共用分支数据，可按字段筛选 |
| 正则 | `getTavernRegexes`、`isCharacterTavernRegexesEnabled`、`formatAsTavernRegexedString`、`replaceTavernRegexes`、`updateTavernRegexesWith` | 读取和应用正则，角色脚本仅可修改当前角色的规则 |
| 脚本与扩展 | `getScriptTrees`、`replaceScriptTrees`、`updateScriptTreesWith`、`getScriptInfo`、`replaceScriptInfo`、`getAllEnabledScriptButtons` | 按 `character` 和 `preset` 分别读写已启用来源的目录和说明。目录含停用项。数据、按钮按 `export_with` 导出，手动启停只影响当前会话 |
| 命令与宏 | `triggerSlash`、`registerMacroLike`、`unregisterMacroLike`、`substitudeMacros` | 正则宏限当前环境。`substitudeMacros` 沿用上游拼写 |
| 提示词 | `injectPrompts`、`uninjectPrompts` | 支持深度、角色、异步过滤和单次注入，注入文本不参与世界书扫描 |
| 独立生成 | `generate`、`generateRaw`、`stopGenerationById`、`stopAllGeneration`、`placeholder_prompt_default_order`、`builtin_prompt_default_order` | 见[消息与生成](#消息与生成)，不提供代理预设或模型列表 |
| 环境与工具 | `initializeGlobal`、`waitGlobalInitialized`、`getLastMessageId`、`getMessageId`、`errorCatched`、`builtin` | `getMessageId` 解析消息 iframe 名称，`builtin.copyText` 依赖浏览器剪贴板 |
| 版本 | `getTavernHelperVersion`、`getTavernVersion` | 分别返回 `4.13.1` 和 `1.21.2` |
| 显示与输入 | `retrieveDisplayedMessage`、`formatAsDisplayedMessage`、`refreshOneMessage` | Android 角色脚本可在 `#chat > .mes .mes_text` 中访问显示正则生成的静态 HTML，脚本与聊天列表共用正则缓存，正文替换沿用消息的网页识别和排版流程。父页面 `head` 中动态增删或修改的 `<style>` 会同步到静态面板。仅面板内容变化时就地更新，保留折叠区的展开状态和消息原文。可转发按钮及绑定了 `onclick` 的列表项、卡片点击。点击时同步单行文本框和下拉框的值，也支持文本框回车和下拉选择。含脚本的独立网页使用自己的样式。输入框映射到草稿，角色脚本提交表单可发送并触发回复 |
| 音频 | `playAudio`、`pauseAudio`、`getCurrentAudio` 及列表和设置接口 | 背景音和环境音独立。播放受 WebView 手势和联网设置限制，设置仅在当前页面生效 |
| 扩展与服务器 | `getExtensionType`、`isInstalledExtension`、`getTavernHelperExtensionId`、`isAdmin` | 识别内置助手和正则。无服务器管理权限，不支持安装扩展、文件托管和批量导入资料 |

### SillyTavern Context

通过 `SillyTavern.getContext()` 读取。下表列出对照命中的字段。

| 用途 | 字段与方法 | 可用范围 |
| --- | --- | --- |
| 会话与角色 | `name1`、`name2`、`chatId`、`getCurrentChatId`、`characters`、`getCharacters`、`tags`、`characterId`、`getCharacterCardFields`、`groups`、`groupId` | 角色列表只含当前角色，索引为 `'0'`。`groups` 为 `[]`，`groupId` 为 `null`，不支持群聊 |
| 消息 | `chat`、`addOneMessage`、`updateMessageBlock`、`messageFormatting`、`saveChat`、`saveReply`、`sendSystemMessage`、`deleteLastMessage` | 修改已有楼层后调用 `saveChat`，增删使用消息接口 |
| 存档与设置 | `chatMetadata`、`updateChatMetadata`、`saveMetadata`、`extensionSettings`、`saveSettingsDebounced` | 元数据按分支保存。扩展设置按角色保存，与扩展变量共用数据 |
| 事件与脚本 | `eventSource`、`eventTypes`、`executeSlashCommandsWithOptions`、`substituteParams`、`substituteParamsExtended`、`registerMacro`、`unregisterMacro` | 支持命名宏。执行命令时传 `handleExecutionErrors: true` 可区分错误与主动中止 |
| 提示词与生成 | `loadWorldInfo`、`saveWorldInfo`、`extensionPrompts`、`setExtensionPrompt`、`generate`、`generateQuietPrompt`、`stopGeneration` | 读取关联世界书，生成类型限 `normal` 和 `quiet`。停止只作用于当前环境的独立请求 |
| 模型 | `onlineStatus`、`maxContext`、`getChatCompletionModel`、`getTokenizerModel`、`getTextTokens`、`getTokenCountAsync`、`chatCompletionSettings`、`powerUserSettings` | `onlineStatus` 返回所选模型或 `no_connection`，不探测服务连通性。Token 数量按文本估算，设置只提供部分字段 |
| 环境 | `uuidv4`、`isMobile`、`getCurrentLocale` | 依赖运行环境，QuickJS 无浏览器页面 |

依赖 `SlashCommandParser`、`Popup`、`registerFunctionTool`、`getRequestHeaders` 或 `sendStreamingRequest` 的扩展暂不能直接使用这些接口。

## 如何复核

在 `app/plugins/tavern/` 运行 `node test/inventory.mjs /path/to/JS-Slash-Runner/@types`。[对照脚本](../app/plugins/tavern/test/inventory.mjs)读取 `function/*.d.ts` 的函数、类和常量，以及 `iframe/exported.sillytavern.d.ts` 的顶层只读字段，并列出缺少的名称。升级适配包或对照版本后，重新核对表格，再按[回归基线](../app/plugins/tavern/README.md#回归基线)和 [Android 真机验收](tavern-android-acceptance.md)检查行为。

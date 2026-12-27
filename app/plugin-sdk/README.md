# Kotlin 原生插件

原生插件与 Android、桌面应用一起编译。内置模块和第三方源码模块使用相同的 [SDK](src/NativePlugin.kt)，可直接编写 Kotlin 和 Compose。应用内的 ZIP 安装入口继续使用 [JS SDK 1](../samples/README.md)。

## 接入模块

1. 参考 [角色书架](../plugins/role-shelf/module.yaml) 建立 KMP 库，在 [project.yaml](../project.yaml) 声明路径。只依赖 `//plugin-sdk`、公开插件接口和所需的库。
2. 实现 `NativePlugin` 的子接口，使用稳定的唯一 ID。用 `required` 声明必需插件，`optional` 声明可选插件。启用时宿主计算必需依赖，不改写用户开关。
3. 在 [shared/module.yaml](../shared/module.yaml) 添加模块依赖，把入口对象加入 [nativePlugins](../shared/src/domain/plugin/NativePlugins.kt)。重新构建并在「我的插件」中开启。

| 能力 | 示例 |
| --- | --- |
| `HomePlugin.Home` | [书架](../plugins/role-shelf/src/RoleShelf.kt)按可见范围加载封面，通过角色 ID 打开会话 |
| `ChatPlugin.Chat`、`Reply` | [剧情阅读](../plugins/galgame/src/Galgame.kt)按需读取对白、流式状态、楼层变量和原有行动选项 |
| `VariablePlugin` | [MVU](../plugins/mvu/src/MvuPlugin.kt)根据世界书和路径重放，绘制独立 Compose 面板 |
| `MemoryPlugin` | [长期记忆](../plugins/memory/src/LongTermMemory.kt)从当前路径的基础记忆中召回事实，并把输出解释为写入或遗忘操作 |

`Settings` 可在插件详情中提供设置，`Panel` 可在会话插件页提供操作。会话通过 `PluginSession.message(index)` 读取本次路径，旧消息按需加载。会话私有数据用 `session.storage`，插件全局数据用 `Settings` 收到的存储。只把可重建的数据交给 `storage.cache`。缓存标识与输入键必须同时匹配，输入键应包含算法版本和实际依赖的输入。消息渲染和插件快照共用 8 MiB、512 条的容量上限。

## 消息渲染节点

会话插件通过 `NativePlugin.renderNodes` 注册，不需要实现界面。

```kotlin
override val renderNodes = listOf(
    RenderNode("time", RenderPoint.AfterRegex, priority = 10) { input, context ->
        if (context.fromUser) null else input.replace("[时间]", "时刻")
    }
)
```

`AfterRegex` 接收显示正则后的整条消息。`AfterParse` 接收单个网页，未识别到网页时接收整条正文。只有网页的 `context.pageIndex` 非空。节点在后台运行，返回 null 保留上游结果。只影响会话显示，和 [JS 节点](../samples/README.md#消息渲染节点)共用排序、缓存和失败回退规则。

默认使用内存缓存。选择 `RenderCachePolicy.Persistent` 时，修改算法需更新节点的 `version`。可在 `AfterParse` 设置 `incremental = true`，接收优先级数值更小的上游节点发布的面板更新。

## 消息与会话记忆

`session.message(index)` 供本地界面读取原文，下标从 0 开始。`message(index, stage)` 可选 `MessageStage.Raw`、`Expanded`、`Display`、`Prompt` 或 `Compact`。展开变量、界面显示与模型输入各有用途。发给模型的上下文使用 `Prompt` 或 `Compact`。精简版在提示词过滤之后处理已执行的变量指令、卡片和插件内容块。

`session.context(recent = 6)` 只读最近的可用消息，有单条摘要时返回摘要，缺少时返回精简正文。用 `summarized` 区分。需要主动补齐时声明 `override val canGenerateSummaries = true`，在挂起函数中显式调用 `session.generateSummaries(6)`。宿主会按模型容量分批，仅生成缺项，调用可能计费。

启用的插件声明 `override val canReadMemory = true` 后，可用 `session.table("event", at = session.size, where = mapOf("place" to placeId))` 查询当前分支的事件。位置是从分支起点计算的消息条数，默认截至本次路径末尾。表格不可用时返回 `null`。按稳定的行 ID、列 ID 读取，使用 `columns` 获取扩展列名、类型和单位。场所、事件、物品分别使用 `place`、`event`、`item`。事件的 `place` 字段引用场所行 ID。

`session.inventoryMapped` 和 `session.locationMapped` 分别表示角色卡是否已映射背包和当前位置。两个开关只提供配置状态，不含变量路径或值。

`MemoryPlugin.writeHint(facts)` 可根据本次提供的旧记录补充写入示例，默认返回空字符串。计算输入预算时可能多次调用，保持无副作用。修改或遗忘记录时，`changes` 只能使用 `visible` 中的 ID。

普通记忆按非空的完整 `path` 唯一，忽略首尾的 `/`。同路径新增会沿用原 ID 替换全文，即使旧记录未被召回。无路径记忆和表格行可有多条。

## 输出与独立请求

`OutputPlugin.fields(session, input)` 声明本轮字段，返回空列表即跳过。声明过程也会用于提示词预览，保持无副作用。`receive` 只接收自己的 JSON 对象，返回值随消息正文版本保存，返回 null 跳过。正常完成时通过 `completed` 通知插件。回看历史直接读取保存的数据。

```kotlin
override fun fields() = listOf(
    OutputField(
        structure = "输出一个 JSON 对象，weather 为字符串。",
        instruction = "根据本轮对白判断天气，用一个词表示。",
        example = buildJsonObject { put("weather", "晴") },
        group = RequestGroup.Named("art"),
        history = 2
    )
)
```

`structure` 可选，用于说明字段类型、必填项和数量限制。`instruction` 说明如何根据对话填写内容，随回复输出和独立请求共用。宿主按本轮任务编号，使用各字段的 `example` 拼出完整输出示例。

一个插件声明多个任务时，为每项填写不同的 `key`，数据块 ID 为 `插件ID/key`。单个任务可省略，沿用插件 ID。默认分组为 `RequestGroup.Default`，跨插件同名组可合并，`RequestGroup.Separate` 始终单发。同一轮、相同模型配置和实际上下文、合并后不超预算时才共用请求。独立请求只接收所需历史及当轮最终正文，不再次触发回复完成事件。

用 `session.message(index).extensions["weather"]` 或 `line.extensions["weather"]` 读取当前插件保存的字段。只返回当前正文版本的数据。默认字段的键为 `""`，也可沿用 `line.extension`。

主模型需要输出插件字段时，把原有正文格式放入 `<lw-reply>`，之后每个任务单独返回 `<lw-plugin id="…">`。旧 JS 插件的 `<lw-data>` 留在正文内。外层协议依赖模型遵循指令，服务端强制整条响应为 JSON 的模型需要另行适配。

## 分发边界

原生代码在宿主进程内运行，构建时只引入可信源码。后续将以独立样例验证桌面 JAR 与 Android 预编译 DEX 的外部安装、用户信任确认、升级兼容和性能成本。

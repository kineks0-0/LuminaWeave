# 酒馆适配包

在本目录运行 `npm ci` 和 `npm test`。测试先检查 TypeScript 类型，再用 esbuild 生成运行资源，最后在 Node 独立上下文中加载网页助手。修改 TS 后一并提交对应的 JS 产物，Kotlin 客户端构建直接读取资源。

| 源码 | 构建产物 |
| --- | --- |
| [入口](src/main.ts)、[网页提取](src/pages.ts)、[助手](src/helper.ts)及其依赖 | [适配包 main.js](../../shared/composeResources/files/plugins/luminaweave.tavern/main.js) |
| [MVU 接口、事件和 Zod 校验](src/mvu.ts) | 适配包 `mvu.js`，按清单独立加载 |
| [MVU 语法](../mvu/typescript/syntax.ts)和[变量操作](../mvu/typescript/operations.ts) | `plugins/mvu/resources/mvu/` 下的 `syntax.js`、`operations.js`，由宿主提供 |

网页通过函数源码组装助手。新增工厂函数时在 `src/main.ts` 的网页包中一并列出，运行时依赖通过参数传入。

## 接口对照

运行 `node test/inventory.mjs /path/to/JS-Slash-Runner/@types` 可列出当前网页适配包缺少的接口。按 4.13.1 的类型声明，`function/*.d.ts` 中 145 个去重后的函数、类和常量有 76 个同名入口，`SillyTavern.getContext()` 中有 43 个字段与 114 个顶层只读声明同名。此检查只比较名称，参数、返回值和行为由回归测试验证。不同环境的权限和功能范围见[酒馆助手](../../samples/README.md#酒馆助手)。

## 会话数据

- [消息](src/messages.ts) 负责楼层筛选、候选回复、增删改与旋转。楼层顺序改变时，尚未提交的变量跟随消息移动。开场白切换由宿主选择分支。
- [变量](src/variables.ts) 统一处理聊天、楼层、角色、预设、全局、脚本和扩展作用域。扩展变量使用当前角色的 `extensionSettings`。
- [世界书](src/worldbooks.ts) 提供已关联条目和 SillyTavern 的 `loadWorldInfo` 数据。[旧版接口](src/lorebook.ts) 复用相同的条目读写逻辑。

## 脚本执行

[运行时](src/runtime.ts) 按到达顺序处理快照，上一轮异步钩子结束后再处理下一轮。切换会话时丢弃旧批次并拒绝未完成的独立生成请求。`pagehide` 只处理一次，卸载后忽略迟到的回复和快照。

[MVU 重放](src/replay.ts) 在初值、变量、解析器和历史楼层不变时只处理追加的楼层。编辑、回退和切换分支会从初值重新计算。网页直接使用宿主标记为 `prepared` 的结果。

[Slash 与 STscript](src/slash.ts) 先按引号、转义、宏和闭包边界拆分命令。执行到命令时再[展开宏](src/macros.ts)，管道和变量的值作为数据传递。同步命令在同一轮提交，独立生成等待宿主回复后继续。每次调用最多执行 10,000 步，循环迭代计入步数，闭包最多嵌套 64 层。

[事件总线](src/events.ts) 按脚本 ID 管理监听器。脚本主动发送的事件在本地执行，并通过当前分支异步转发给其他运行环境。来源标识用于跳过回送。宿主直接派发按钮、生成和提示词回调，监听器可在本地修改请求。

## 宿主接口 4

`generate` 和 `generateRaw` 与主聊天共用 `CHAT_COMPLETION_SETTINGS_READY`，先执行 QuickJS 角色脚本，再等待网页脚本。宿主按修改后的消息计算预算。角色脚本的常驻提示词在该事件中注入一次。消息网页自己的注入随请求发送。每个并发请求单独接收异步回调。

## 宿主接口 3

当前快照提供选定角色、身份和模型信息。脚本按需读取当前预设、正则和已关联世界书。聊天元数据随分支保存，楼层旋转使用 `{at, middle, end, remove: 0, rows: []}` 调整原有消息顺序。宿主拒绝要求更高接口版本的适配包。

### 独立生成（宿主接口 2）

快照提供 `hostApi`。旧宿主仍可使用同步接口，独立生成会提示升级。每个 QuickJS 会话或 WebView 独立编号。调用方的 `generation_id` 用于事件与停止，宿主只使用内部数字编号。

| 方向 | 数据 | 作用 |
| --- | --- | --- |
| 脚本到宿主 | `requests: [{id, method, params}]` | 随动作批次提交生成请求 |
| 脚本到宿主 | `requests: [{id, method: 'stop'}]` | 取消同一运行环境中的请求 |
| 宿主到脚本 | `{id, started: true}` | 通过权限、模型和预算检查 |
| 宿主到脚本 | `{id, delta, reasoning?}` | 追加正文或思考片段 |
| 宿主到脚本 | `{id, result}` 或 `{id, error}` | 完成或拒绝 Promise |

`overrides` 仅影响当次提示词。历史支持 `prompts`、`author_note` 和 `with_depth_entries`。`custom_api` 可指定当前 OpenAI 兼容服务、当前模型和不高于模型配置的输出上限。密钥由应用配置。

## 离线依赖

QuickJS 将支持的模块名和带版本的 CDN 路径映射到内置库，Android 网页和角色脚本也可通过 ESM 引用已启用的内置库，模块与具名导出见 [TavernModules](../../shared/src/domain/plugin/TavernModules.kt)。Android 的「网页依赖 → Vue 3」提供 Vue 3.5.22 的 ESM 浏览器构建，支持裸模块名及常见 unpkg、jsDelivr 和 esm.sh 地址。离线页面加载该模块时允许模板编译所需的 `unsafe-eval`，仍禁止联网。升级时同时更新 [模块和许可](../../shared/resources@android/tavern/)。

## 回归基线

在 `app/` 下运行。样本目录可选，缺少时 JUnit 跳过对应的外部样本。若本机运行了 OpenAI 兼容模型服务，设置 `TAVERN_LOCAL_MODEL` 和 `TAVERN_LOCAL_PORT`（默认 8080）可额外验证脚本按钮、流式回调和独立回答。用例只向 `127.0.0.1` 发送内置测试对话。

```sh
./kotlin test -m mvu -p jvm
MVU_CARDS_DIR=/path/to/MagVarUpdate/example/artifact \
TAVERN_CARDS_DIR=/path/to/png-cards \
./kotlin test -m shared -p jvm --include-classes '*Tavern*Test' --include-classes '*Mvu*Test'
```

| 场景 | 检查项 | 用例 |
| --- | --- | --- |
| 真实 PNG 目录 | 核对导入导出。QuickJS 使用卡片数据验证开场白、楼层变量与世界书编辑，不执行外部卡片脚本 | TavernRealCardTest |
| MVU 示例的 5 张卡 | 初值覆盖、命令钩子、剧情和变量拆分。「青空 理」覆盖导入、助手追加跨日消息、切换开场白和数据库重开 | TavernRealCardTest |
| 生命周期与重放 | 多脚本启动、加载失败清理、卸载、异步快照顺序、增量重放与冷启动的楼层宏 | lifecycle.test.mjs、TavernWorkerTest、TavernMvuTest |
| 传统 MVU、Zod | 分支重放、变量校验、恢复 | TavernNativeMvuTest、TavernZodTest |
| 网页与多脚本 | 页面提取、按钮、事件、变量作用域、Slash、世界书修改 | TavernPageTest、TavernWorkerTest、TavernHelperTest |
| 会话数据 | 候选隔离、批量编辑、扩展变量、跨会话异步更新、世界书分组与递归 | data.test.mjs |
| STscript 与事件 | 闭包、管道、中止、宏、独立生成、跨页面事件与监听清理 | script.test.mjs、TavernHelperTest、TavernWorkerTest |
| 会话上下文 | 资料读取、扩展设置、注入、旧版世界书、元数据保存与楼层旋转 | TavernContextTest、context.test.mjs |
| 独立生成 | 本地模型、模拟模型、流式输出、停止、切换会话、发送前回调、注入次数与最终预算 | TavernGenerationTest、generation.test.mjs |

适配包打包使用 `./scripts/pack-plugins.sh`。共用解析器和变量操作随应用发布。

### Android 状态栏验收

1. 导入「青空 理」，选开场白 3。展开角色信息、切换「仅显示变更」，再打开全屏网页。切换开场白 2 后切回，核对身份和时间。
2. 通过助手追加角色消息 `夜深了。<UpdateVariable>_.set('时间', '09:00', '01:00');</UpdateVariable> <StatusPlaceHolderImpl/>`。正文与状态栏应分开显示，时间变为次日 01:00。切换分支再返回、冷启动后分别核对日期和差量。
3. 导入 `青空 理_initvar_variant.png`，选开场白 4。在全屏状态栏展开「理的信息」，开启「仅显示变更」，核对好感度从 0 变为 60、主导感从 0.1 变为 1。

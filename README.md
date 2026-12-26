<p align="center">
  <img src="app/androidApp/res/mipmap-xxxhdpi/ic_blue_b2.png" width="88" alt="LuminaWeave 应用图标">
</p>

<h1 align="center">LuminaWeave</h1>

<p align="center">轻量、可扩展的 AIRP 客户端 · <strong>早期开发阶段</strong></p>

<p align="center">
  <a href="https://github.com/kineks0-0/LuminaWeave/releases/latest"><strong>下载 Android 版</strong></a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="docs/guide/README.md">使用指南</a> ·
  <a href="#开发指南">开发指南</a>
</p>

- **轻量**　基于 KMP 构建，按需加载资源，降低运行开销。数据本地存储，无需额外部署服务器。
- **开箱即用**　快速接入模型服务，导入角色卡即可开始对话。支持导入酒馆预设与世界书，提供自动记忆管理，无需繁琐配置。
- **可扩展**　支持通过插件自定义界面、扩展交互、编排提示词与独立调用模型。酒馆兼容、角色书架、剧情阅读等功能均通过内置插件实现。
- **性能优化**　针对长对话、流式输出与复杂前端卡，采用长消息分段渲染、平滑滚动、WebView 复用与快照缓存等优化手段，减少渲染开销，提升阅读与交互流畅度。

## 界面预览

<p align="center">
  <img src="docs/images/chat.png" width="19%" alt="守钟人对话中的 MVU 网页卡，显示旧城钟楼的时间、天气、信任度和两个剧情选项">
  <img src="docs/images/shelf.png" width="19%" alt="角色书架插件首页，双列展示守钟人、知夏、阿岚、南星等角色封面">
  <img src="docs/images/options.png" width="19%" alt="会话选项中的聊天模型、旅行者身份和世界书、预设、会话插件等快捷入口">
  <img src="docs/images/branches.png" width="19%" alt="守钟人的分支总览，展示翻看怀表、追上楼去和转身离开后的不同剧情">
  <img src="docs/images/novel.png" width="19%" alt="剧情阅读插件的视觉小说界面，展示守钟人立绘、对白和两个行动选项">
</p>

## 主要功能

### 插件与酒馆生态

- **插件扩展**　支持安装第三方插件，自定义界面与交互逻辑，扩展提示词编排、模型调用与消息处理能力。
- **[OpenUI](docs/guide/plugins.md#openui-交互卡片)**　Android 端可在同一条助手回复中显示多张原生交互卡片，选择结果可填入草稿。
- **酒馆预设**　支持导入 SillyTavern 预设，自定义提示词内容、注入位置与排列顺序，预览模型输入。
- **酒馆兼容**　支持前端卡渲染、部分酒馆助手接口、MVU 变量管理与网页交互。
- **世界书与正则**　自定义世界书触发规则与注入方式，通过正则表达式处理消息内容和显示效果。

### 角色与对话

- **角色与身份**　导入 PNG 或 JSON 角色卡，切换开场白，为不同会话设置身份。
- **会话与分支**　从历史消息创建新分支，在「分支总览」中查看和切换不同剧情。
- **输入预测**　根据对话上下文提供回复建议，输入时可智能补全，支持单独配置预测模型。
- **后台生成**　Android 端支持切换应用或锁屏后继续生成回复，无需停留在聊天界面等待。
- **记忆管理**　查看、编辑或重新生成摘要，手动压缩时可指定保留最近多少条消息原文。

### 数据管理

- **聊天记录**　支持导入和导出 LuminaWeave JSON，也可导入 FurryBar TXT 和 SillyTavern 单人聊天 JSONL。酒馆的候选回复会保留为可续写的剧情分支。
- **数据备份**　按需选择会话、角色、预设等数据，导出为 ZIP 备份或从备份中恢复。

## 快速开始

1. **下载安装**　当前源码最低支持 Android 8.0（API 26）。前往 [GitHub Releases](https://github.com/kineks0-0/LuminaWeave/releases/latest) 下载 APK，优先选择 `arm64-v8a`，不确定时选择 `universal`。
2. **配置模型**　在「AI 助手」中选择服务商，填写 API 密钥并选择模型。
3. **开始对话**　直接与 AI 助手聊天，或前往「资料库 → 角色」导入角色卡。

> 需自备模型服务，支持 OpenAI Chat Completions 与 Responses 协议。更多操作见[使用指南](docs/guide/README.md)。

## 酒馆兼容与前端卡

支持 SillyTavern V2、V3 角色卡，兼容酒馆预设、世界书与正则脚本。

在 Android 的「设置 → 酒馆兼容」开启内置插件后，可在聊天中打开前端卡。

- **前端卡与离线依赖**　支持 HTML、CSS 和 JavaScript。启用对应的内置库后，常见的 Vue 3 表单和使用 jQuery、Lodash、Zod 的脚本可离线运行。
- **酒馆助手与脚本**　支持部分 TavernHelper 和 SillyTavern Context 接口，可读写消息、变量和关联世界书，执行常用 Slash 命令、STscript、宏和事件回调。
- **消息与生成**　`/send` 追加用户消息，`/trigger` 让模型回复。`/gen`、`/genraw` 和助手的 `generate`、`generateRaw` 将结果返回卡片，默认不写入聊天记录。
- **MVU 变量**　支持初始变量、按楼层更新、分支重放和部分 Zod 校验脚本。

> 内嵌网页目前仅支持 Android。依赖酒馆原生界面或未适配扩展的卡片可能无法完整运行。只为可信卡片开放对话访问权限，点击生成按钮可能产生模型费用。

[示例角色卡](app/samples/tavern-page.json) · [网页权限设置](docs/guide/tavern.md#酒馆网页权限) · [兼容接口说明](app/samples/README.md#酒馆助手) · [兼容性矩阵](docs/tavern-compatibility.md) · [Android 真机验收](docs/tavern-android-acceptance.md)

## 开发指南

LuminaWeave 基于 Kotlin Multiplatform 与 Compose Multiplatform 构建，Android 与桌面端共享核心业务逻辑和界面代码。

- **客户端开发**　[技术架构](docs/architecture.md) · [工程结构与构建](app/README.md)
- **插件开发**　[开发指南](app/samples/README.md) · [示例插件](app/samples/) · [TypeScript 类型声明](app/samples/lumina.d.ts)

> 项目仍处于早期开发阶段，插件 API 尚未稳定。桌面端目前主要用于开发调试。

## 参与贡献

欢迎[反馈问题](https://github.com/kineks0-0/LuminaWeave/issues/new?template=bug.yml)、[提出建议](https://github.com/kineks0-0/LuminaWeave/issues/new?template=feature.yml)，也欢迎提交 Pull Request！

> 提交反馈前，请移除 API 密钥、私人对话及其他敏感信息。

## 致谢

LuminaWeave 的诞生离不开以下开源项目及其社区的长期积累与贡献。

- **[SillyTavern](https://github.com/SillyTavern/SillyTavern)** — 为角色扮演、提示词编排与角色卡生态奠定了基础。
- **[酒馆助手（Tavern Helper）](https://github.com/N0VI028/JS-Slash-Runner)** — 为前端卡交互与脚本扩展提供了丰富的可能性。
- **[MVU](https://github.com/MagicalAstrogy/MagVarUpdate)** — 为变量管理与动态剧情交互提供了设计思路与技术参考。

感谢所有为酒馆生态贡献角色卡、预设、脚本与工具的创作者。

## 许可证

LuminaWeave 采用 [MIT 许可证](LICENSE) 开源。

项目使用的第三方组件与资源遵循各自的许可协议，详见[第三方声明](THIRD_PARTY_NOTICES.md)。

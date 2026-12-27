# 第三方组件与资源

LuminaWeave 的 [MIT 许可证](LICENSE) 适用于项目自身代码。下表列出直接依赖和随应用分发的主要资源。依赖版本以 [共享模块](app/shared/module.yaml)、[Android 模块](app/androidApp/module.yaml)、[桌面模块](app/desktopApp/module.yaml) 和 [版本目录](app/libs.versions.toml) 为准。

## 图标与模型目录

| 来源 | 用途 | 许可原文 |
| --- | --- | --- |
| [Lobe Icons](https://github.com/lobehub/lobe-icons) | 服务商图标 | [MIT](app/shared/composeResources/files/LobeIcons-LICENSE.txt) |
| [Lucide](https://github.com/lucide-icons/lucide) | 界面图标 | [ISC 及 Feather 的 MIT 声明](app/shared/composeResources/files/Lucide-LICENSE.txt) |
| [Models.dev](https://github.com/anomalyco/models.dev) | 内置模型目录 | [MIT](app/shared/composeResources/files/Models.dev-LICENSE.txt) |

[OpenUncensored](https://openuncensored.com/icon.svg)、[TypeSafe](https://typesafe.ai/) 和 [Jina](https://jina.ai/icons/favicon-128x128.png) 的品牌图标取自各自官网，用于识别服务商和模型。

## 网页与脚本

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| [Tailwind CSS Browser](https://github.com/tailwindlabs/tailwindcss/tree/v4.1.12) | 4.1.12 | [MIT](app/shared/composeResources/files/TailwindCSS-LICENSE.txt) |
| [Vue](https://github.com/vuejs/core/tree/v3.5.22) | 3.5.22 | [MIT](app/shared/resources@android/tavern/Vue-LICENSE.txt) |
| [jQuery](https://github.com/jquery/jquery/tree/3.7.1) | 3.7.1 | [MIT](app/shared/composeResources/files/jQuery-LICENSE.txt) |
| [MagVarUpdate](https://github.com/MagicalAstrogy/MagVarUpdate/tree/d8c59bf) | d8c59bf | [MIT](app/shared/composeResources/files/MagVarUpdate-LICENSE.txt) |
| [JSON5](https://github.com/json5/json5) | 2.2.3 | MIT |
| [jsonrepair](https://github.com/josdejong/jsonrepair) | 3.14.0 | ISC |
| [math.js](https://github.com/josdejong/mathjs) | 12.4.2 | Apache-2.0 |
| [Lodash](https://github.com/lodash/lodash) | 4.18.1 | MIT |
| [js-yaml](https://github.com/nodeca/js-yaml) | 4.3.3 | MIT |
| [fast-json-patch](https://github.com/Starcounter-Jack/JSON-Patch) | 3.1.1 | MIT |
| [Zod](https://github.com/colinhacks/zod) | 4.6.5 | MIT |
| [quickjs-kt](https://github.com/dokar3/quickjs-kt/tree/v1.1.3) | 1.1.3 | [Apache-2.0](app/shared/composeResources/files/Apache-2.0-LICENSE.txt) |
| [QuickJS](https://github.com/bellard/quickjs/tree/25197744030a9659b5a6e6f861ae78981b5fce07) | quickjs-kt 所用版本 | [MIT](app/shared/composeResources/files/QuickJS-LICENSE.txt) |
| [c-vector](https://github.com/eteran/c-vector/tree/774773d4cb1e66dd736e90e7f482d4f22af464c6) | quickjs-kt 所用版本 | [MIT](app/shared/composeResources/files/c-vector-LICENSE.txt) |

JSON5、jsonrepair、math.js、Lodash、js-yaml、fast-json-patch、Zod 及 js-yaml 依赖的 argparse 随 WebJars 分发。各自的许可文件位于包内 `META-INF/resources/webjars/<组件>/<版本>/`。

## 客户端与模型接入

- [Thesys OpenUI 1.3.1](https://github.com/thesysdev/openui) 提供 Android 原生交互组件，使用 [MIT 许可证](app/shared/composeResources/files/OpenUI-LICENSE.txt)。

- [Kotlin](https://github.com/JetBrains/kotlin)、[kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform)、[AndroidX](https://github.com/androidx/androidx)、[Multiplatform Markdown Renderer](https://github.com/mikepenz/multiplatform-markdown-renderer)、[Coil 3.6.3](https://github.com/coil-kt/coil)、[Koog](https://github.com/JetBrains/koog) 和 [Ktor](https://github.com/ktorio/ktor) 使用 [Apache-2.0](app/shared/composeResources/files/Apache-2.0-LICENSE.txt)。
- [Kotensor 1.2.0](https://github.com/TSPstudio/kotensor) 用于本地 BPE 分词，采用 [Apache 2.0](app/shared/composeResources/files/Apache-2.0-LICENSE.txt)，见 [版权声明](app/shared/composeResources/files/Kotensor-NOTICE.txt)。OpenAI 编码使用 Xenova 转换的 [cl100k_base](https://huggingface.co/Xenova/gpt-4) 和 [o200k_base](https://huggingface.co/Xenova/gpt-4o)，参见 [tiktoken 许可](app/shared/composeResources/files/tiktoken-LICENSE.txt)。DeepSeek 和 Qwen 的分词资源按需从各自的模型仓库下载。
- 桌面端使用 [Logback 1.6.8](https://github.com/qos-ch/logback/tree/v_1.6.8)，可按 [EPL-2.0 或 LGPL-2.1](https://logback.qos.ch/license.html) 使用。

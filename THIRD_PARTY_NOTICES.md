# 第三方组件与资源

LuminaWeave 的 [MIT 许可证](LICENSE) 适用于项目自身代码。下表列出直接依赖和随应用分发的主要资源。依赖版本以 [共享模块](app/shared/module.yaml)、[Android 模块](app/androidApp/module.yaml)、[桌面模块](app/desktopApp/module.yaml) 和 [版本目录](app/libs.versions.toml) 为准。

## 图标与模型目录

| 来源 | 用途 | 许可原文 |
| --- | --- | --- |
| [Lobe Icons](https://github.com/lobehub/lobe-icons) | 服务商图标 | [MIT](app/shared/composeResources/files/LobeIcons-LICENSE.txt) |
| [Lucide](https://github.com/lucide-icons/lucide) | 界面图标 | [ISC 及 Feather 的 MIT 声明](app/shared/composeResources/files/Lucide-LICENSE.txt) |
| [Models.dev](https://github.com/anomalyco/models.dev) | 内置模型目录 | [MIT](app/shared/composeResources/files/Models.dev-LICENSE.txt) |

## 网页与脚本

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| [Tailwind CSS Browser](https://github.com/tailwindlabs/tailwindcss/tree/v4.1.12) | 4.1.12 | [MIT](app/shared/composeResources/files/TailwindCSS-LICENSE.txt) |
| [jQuery](https://github.com/jquery/jquery/tree/3.7.1) | 3.7.1 | [MIT](app/shared/composeResources/files/jQuery-LICENSE.txt) |
| [Lodash](https://github.com/lodash/lodash) | 4.18.1 | MIT |
| [js-yaml](https://github.com/nodeca/js-yaml) | 4.3.3 | MIT |
| [fast-json-patch](https://github.com/Starcounter-Jack/JSON-Patch) | 3.1.1 | MIT |
| [Zod](https://github.com/colinhacks/zod) | 4.6.5 | MIT |
| [quickjs-kt](https://github.com/dokar3/quickjs-kt/tree/v1.1.3) | 1.1.3 | [Apache-2.0](app/shared/composeResources/files/Apache-2.0-LICENSE.txt) |
| [QuickJS](https://github.com/bellard/quickjs/tree/25197744030a9659b5a6e6f861ae78981b5fce07) | quickjs-kt 所用版本 | [MIT](app/shared/composeResources/files/QuickJS-LICENSE.txt) |
| [c-vector](https://github.com/eteran/c-vector/tree/774773d4cb1e66dd736e90e7f482d4f22af464c6) | quickjs-kt 所用版本 | [MIT](app/shared/composeResources/files/c-vector-LICENSE.txt) |

Lodash、js-yaml、fast-json-patch、Zod 及 js-yaml 依赖的 argparse 随 WebJars 分发。各自的许可文件位于包内 `META-INF/resources/webjars/<组件>/<版本>/`。

## 客户端与模型接入

- [Kotlin](https://github.com/JetBrains/kotlin)、[kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform)、[AndroidX](https://github.com/androidx/androidx)、[Coil 3.6.3](https://github.com/coil-kt/coil)、[Koog](https://github.com/JetBrains/koog) 和 [Ktor](https://github.com/ktorio/ktor) 使用 [Apache-2.0](app/shared/composeResources/files/Apache-2.0-LICENSE.txt)。
- [JTokkit 1.1.0](https://github.com/knuddelsgmbh/jtokkit/tree/1.1.0) 用于估算词元数量，采用 [MIT](app/shared/composeResources/files/JTokkit-LICENSE.txt)。相关分词实现见 [tiktoken](https://github.com/openai/tiktoken) 及其 [MIT 许可](app/shared/composeResources/files/tiktoken-LICENSE.txt)。
- 桌面端使用 [Logback 1.6.8](https://github.com/qos-ch/logback/tree/v_1.6.8)，可按 [EPL-2.0 或 LGPL-2.1](https://logback.qos.ch/license.html) 使用。

# LuminaWeave 客户端

LuminaWeave 使用 Kotlin Multiplatform 和 Compose Multiplatform 开发 Android 与桌面端（JVM）应用。两个平台共用 [LuminaApp](shared/src/App.kt) 入口、界面和会话逻辑。

[快速运行](#快速运行) · [工程结构](#工程结构) · [构建与发布](#构建与发布) · [测试](#测试) · [常用脚本](#常用脚本)

## 开发环境

在 IntelliJ IDEA 中打开 `app/`，或从仓库根目录进入客户端工程。后续命令均在该目录下执行。

```sh
cd app
```

- **Kotlin 工具链**　首次运行项目自带的 [kotlin](kotlin) 或 [kotlin.bat](kotlin.bat) 时，脚本会自动下载指定版本的工具链。
- **Android**　构建需要 Android SDK。使用启动脚本还需要 Python 3，并将 SDK 的 `platform-tools` 目录加入 `PATH`，确保可直接运行 `adb`。
- **Windows**　在 PowerShell 中用 `.\kotlin.bat` 替换 `./kotlin`，用 `py` 替换 `python3`。

## 快速运行

### Android

连接已授权的设备或启动模拟器。脚本会构建、安装并启动 Debug 版应用。

```sh
python3 scripts/run-android.py
```

连接多台设备时，用 `adb devices` 查看序列号，再用 `-s` 指定设备。下面以模拟器 `emulator-5554` 为例。

```sh
python3 scripts/run-android.py -s emulator-5554
```

### 更新 OpenUI 提示词

Android 构建直接使用仓库里的 [完整提示词](plugins/openui/resources/openui/system-prompt.txt)。更新 OpenUI SDK、生成器或正文混排规则时，在安装了 JDK 和 Node.js 的环境中执行一次生成。脚本从 Android Debug 的依赖中读取 IntelligentUI 组件和官方提示词选项，使用 `@openuidev/lang-core` 生成正文。

```sh
./kotlin build -m androidApp -p android
npm ci --prefix scripts/openui --ignore-scripts
npm run --prefix scripts/openui generate
npm run --prefix scripts/openui check
```

### 桌面端

```sh
./kotlin run -m desktopApp
```

> 桌面端主要用于开发调试，不支持内嵌酒馆网页。API 密钥会以明文保存在本地数据库中。

## 工程结构

[project.yaml](project.yaml) 声明客户端模块，依赖版本集中在 [libs.versions.toml](libs.versions.toml) 和各模块的 `module.yaml` 中。

| 目录 | 职责 |
| --- | --- |
| [androidApp/](androidApp/) | Android 应用入口、资源和平台配置 |
| [desktopApp/](desktopApp/) | 桌面端应用入口与窗口配置 |
| [plugin-sdk/](plugin-sdk/) | Kotlin 与 Compose 原生插件接口 |
| [plugins/](plugins/) | 角色书架、剧情阅读、MVU 与长期记忆 |
| [shared/src/](shared/src/) | 两个平台共用的界面、业务逻辑和数据访问代码 |
| [shared/src@android/](shared/src@android/) | Android 平台实现，包括 WebView 与前端卡渲染 |
| [shared/src@jvm/](shared/src@jvm/) | 桌面端的平台实现 |
| [shared/composeResources/](shared/composeResources/) | 共享资源与内置插件 |
| [samples/](samples/) | 插件 SDK、类型声明与示例 |
| [scripts/](scripts/) | 运行、构建与打包脚本 |

### 共享代码

| 包 | 职责 |
| --- | --- |
| [app](shared/src/app/) | 应用状态、导航、会话恢复与插件管理 |
| [ui](shared/src/ui/) | 聊天、会话、资料库和设置界面，以及通用组件与主题 |
| [domain](shared/src/domain/) | 会话分支、角色与身份、提示词组合、记忆压缩和模型输入预算 |
| [data](shared/src/data/) | 本地 Room 存储、数据导入导出和模型服务请求 |
| [platform](shared/src/platform/) | 平台能力与密钥管理接口，对应实现位于 [Android](shared/src@android/platform/) 和 [JVM](shared/src@jvm/platform/) 源集 |

业务模型按功能放在 `domain` 下。例如，[Conversation](shared/src/domain/chat/Conversation.kt) 通过 [ConversationStore](shared/src/domain/chat/ConversationStore.kt) 保存会话，通过 [ChatClient](shared/src/domain/llm/ChatClient.kt) 调用模型。模块协作与数据流见[技术架构](../docs/architecture.md)。

## 构建与发布

只需生成构建产物时，按目标选择一条命令。产物位于 `app/build/`。

```sh
# Android Debug
./kotlin build -m androidApp -p android

# 桌面端
./kotlin build -m desktopApp -p jvm

# 全部模块
./kotlin build
```

### Android Release 签名

首次配置时，将[签名模板](key.properties.example)复制为同目录下的 `key.properties`，填写密钥库路径、别名和密码。`storeFile` 使用绝对路径，Windows 路径使用正斜杠。请勿提交签名文件或密码。

单独构建 Release APK 时运行下列命令。未提供 `key.properties` 时，生成的 APK 未签名。

```sh
./kotlin build -m androidApp -p android -v release
```

### 生成发布安装包

配置签名后，运行发布脚本可一次生成两种架构配置的 APK。

```sh
python3 scripts/build-apks.py
```

脚本从 [androidApp/module.yaml](androidApp/module.yaml) 读取 `versionName`，在临时目录中构建，检查 APK 内的原生库架构和 Baseline Profile 后写入 `app/build/release/`。

[启动规则](androidApp/src/baseline-prof.txt) 覆盖本地数据恢复、聊天页和角色书架。规则使用混淆前的类名和方法名，重命名相关入口时需同步更新。只改规则时也请用发布脚本构建，避免 Kotlin CLI 复用旧 APK。

| 文件名 | 支持的架构 |
| --- | --- |
| `LuminaWeave-v<版本号>-arm64-v8a.apk` | arm64-v8a |
| `LuminaWeave-v<版本号>-universal.apk` | arm64-v8a、armeabi-v7a、x86、x86_64 |

## 测试

```sh
# 共享模块的 JVM 测试
./kotlin test -m shared -p jvm

# 指定模块的所有平台测试，以 shared 为例
./kotlin test -m shared

# 全部测试
./kotlin test
```

[持续集成工作流](../.github/workflows/ci.yml)构建 Android Debug 和桌面端，并在 Linux 上使用 `xvfb-run` 运行共享模块的 JVM 测试。仅修改 Markdown、`docs/` 或 Issue 模板时，推送和拉取请求不会触发该工作流。

## 常用脚本

| 脚本 | 用途 |
| --- | --- |
| [run-android.py](scripts/run-android.py) | 构建、安装并启动 Android 调试版，支持通过 `-s` 或 `ANDROID_SERIAL` 选择设备 |
| [build-apks.py](scripts/build-apks.py) | 构建并检查签名发布包的原生库架构 |
| [pack-plugins.sh](scripts/pack-plugins.sh) | 根据内置插件清单打包 ZIP |

### 打包内置 JS 插件

在能调用 `python3` 的 Bash 环境中运行。脚本从[内置插件目录](shared/composeResources/files/plugins/)读取清单和脚本，输出到 `app/build/<插件 ID>-<版本号>.zip`。如果已安装 Node.js，还会检查 JavaScript 语法。

```sh
# 默认打包酒馆网页适配包
./scripts/pack-plugins.sh

# 按插件 ID 打包
./scripts/pack-plugins.sh luminaweave.tavern

# 打包全部内置 JS 插件
./scripts/pack-plugins.sh --all
```

## 相关文档

- [项目首页](../README.md) · [技术架构](../docs/architecture.md) · [插件开发指南](samples/README.md)
- [Kotlin Multiplatform](https://www.jetbrains.com.cn/en-us/help/kotlin-multiplatform-dev/get-started.html) · [Kotlin Toolchain](https://kotlin-toolchain.org/dev/) · [Compose Multiplatform](https://kotlinlang.org/compose-multiplatform/)

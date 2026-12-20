<p align="center">
  <img src="app/androidApp/res/mipmap-xxxhdpi/ic_blue_b2.png" width="88" alt="LuminaWeave 应用图标">
</p>

<h1 align="center">LuminaWeave</h1>

<p align="center">轻量、可扩展的 AIRP 客户端 · <strong>早期开发阶段</strong></p>

<p align="center">
  <a href="#快速开始">快速开始</a> ·
  <a href="#酒馆兼容与前端卡">酒馆兼容与前端卡</a> ·
  <a href="app/samples/README.md">插件开发</a> ·
  <a href="#从源码运行">从源码运行</a>
</p>

- **轻量**　直连模型服务，聊天记录和角色资料保存在本地，无需额外部署服务器。
- **开箱即用**　自动生成会话标题，按需在后台压缩记忆，支持快速切换角色、会话、分支和模型。
- **可扩展**　通过插件自定义界面、编排提示词或发起独立的模型请求。酒馆兼容也由内置插件实现。
- **性能优化**　长消息分段渲染，前端卡缓存网页高度和快照，减少滚动卡顿和布局跳动。

## 界面预览

<p align="center">
  <img src="docs/images/chat.png" width="19%" alt="守钟人对话中的 MVU 网页卡，显示旧城钟楼的时间、天气、信任度和两个剧情选项">
  <img src="docs/images/sidebar.png" width="19%" alt="侧栏中的置顶角色、最近会话和消息预览">
  <img src="docs/images/sessions.png" width="19%" alt="会话列表中的角色头像、会话搜索、角色筛选和消息预览">
  <img src="docs/images/preset.png" width="19%" alt="标准预设中的提示词顺序与世界书开关">
  <img src="docs/images/settings.png" width="19%" alt="聊天模型、输入预测和分词资源设置">
</p>

## 主要功能

- **角色与身份**　导入 PNG 或 JSON 角色卡，切换开场白，为不同会话设置身份。
- **会话与分支**　从历史消息创建新分支，在「分支总览」中查看和切换不同剧情。
- **记忆管理**　查看、编辑或重新生成摘要，手动压缩时可指定保留最近多少条消息原文。
- **提示词编排**　内置「标准」和「精简」两套预设，支持调整提示词顺序、世界书触发规则和正则替换，预览模型输入。

## 快速开始

1. 在「AI 助手」会话中点「选择服务商」，添加 DeepSeek 或自定义服务。
2. 按需填写接口地址和 API 密钥，选择模型或输入模型 ID，保存后即可聊天。
3. 在「资料库 → 角色」中新建角色或导入角色卡。

自定义服务支持 OpenAI Chat Completions 和 Responses 协议。插件安装与网页权限设置见[使用指南](docs/README.md)。

## 酒馆兼容与前端卡

支持导入 SillyTavern V2、V3 角色卡。Android 端可在对话中显示前端卡的网页样式、状态栏和交互选项，也可点按打开网页。

从「设置 → 酒馆兼容」或「资料库 → 我的插件 → 酒馆兼容」启用。插件支持部分[酒馆助手接口](app/samples/README.md#酒馆助手)和 MVU 变量读写，依赖其他扩展的前端卡可能无法完整运行。

### 长消息与网页性能

长回复只绘制可见部分，回看时复用排版尺寸、正则处理和网页识别结果。网页回收后默认保留原高度和最后一帧画面，滑回时先显示快照。

在「酒馆兼容 → 网页性能」中可设置网页恢复时机、WebView 预热、实例复用和离屏保留数量。

## 从源码运行

Android 与桌面端共用 Kotlin Multiplatform 和 Compose 代码。桌面端用于开发调试，不支持内嵌酒馆网页，API 密钥会以明文保存在本地数据库中。

在 IntelliJ IDEA 中打开 `app/`，或从仓库根目录按需执行下列命令。Android 启动脚本需要 Python 3、Android SDK 和可从命令行调用的 `adb`。Windows 使用 `py` 和 `kotlin.bat`。

```sh
cd app

# Android 调试版，自动构建、安装并启动
python3 scripts/run-android.py

# 桌面端
./kotlin run -m desktopApp

# 单独构建与测试
./kotlin build -m androidApp -p android
./kotlin build -m desktopApp -p jvm
./kotlin test -m shared -p jvm
```

连接多台设备时，用 `adb devices` 查看序列号，再运行 `python3 scripts/run-android.py -s <序列号>`。

构建产物位于 `app/build/`。项目结构见[客户端工程说明](app/README.md)。

### Android Release 签名

将[签名配置模板](app/key.properties.example)复制为 `app/key.properties`，填好后在 `app/` 下运行构建命令。未提供该文件时会生成未签名的 APK。

```sh
./kotlin build -m androidApp -p android -v release
```

## 插件开发

插件系统处于**早期开发阶段**，API 尚未稳定。

[插件开发指南](app/samples/README.md) · [TypeScript 类型声明](app/samples/lumina.d.ts)

## 许可证

[MIT 许可证](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md)

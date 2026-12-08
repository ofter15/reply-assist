# 回复助手

回复助手是一套 Android 聊天辅助工具。它把导入的微信私聊按联系人保存在手机上，用所选模型提供聊天建议和回复草稿。草稿由你审阅、复制并发送。

## 安装和使用

1. 用 Android Studio 打开 `android/`，同步 Gradle 后安装到 Android 8.0（API 26）或更新版本的设备。也可以用下文的命令构建 APK。
2. 在 App 首页分别点击「AI 建议」和「回复草稿」，选择厂商和具体型号，并填入自己申请的 API Key。支持 DeepSeek、阿里云百炼、Google Gemini 和火山方舟。
3. 导入聊天记录，或点击「新增联系人」创建空工作区。在「我的资料」填写可聊信息和通用风格，在联系人菜单的「专属档案」补充对这个人的称呼、经历和关系方向。
4. 在聊天页下方用「问 AI」请求建议或开场话题。粘贴对方的消息，必要时附图，然后点「生成」起草回复。点「回法」调整本次用意。建议问答在本机保留 24 小时，只用于后续「问 AI」。
5. 首页的「生成资料」可以从历史生成个人或联系人的独立资料版本。到对应资料页查看、编辑或启用。原有资料保留为「资料1」。

图片需要由支持图片输入的型号处理。点击生成时，App 会把用于本次生成的上下文发送给所选厂商；聊天原始库和各厂商的密钥保存在手机上，密钥由 Android Keystore 加密。

## 微信聊天记录怎么导入

**微信聊天记录导出由第三方项目 WeFlow 提供。** WeFlow 由 `hicccc77` 发起。本仓库提供 Android 回复助手和用于转换导出文件的 Windows 打包器。感谢 WeFlow 原作者、分支维护者和贡献者。

### 到 WeFlow 项目下载导出工具

- **WeFlow 原作者版**由 `hicccc77` 发布。到原项目的 Releases 下载 Windows 安装包，并查看该项目的使用说明。 [原项目下载页](https://github.com/hicccc77/WeFlow/releases) · [原项目主页](https://github.com/hicccc77/WeFlow)
- **本导入流程实际验证的是 `334456777` 维护的 WeFlow Rust CLI 分支**。如果按下方步骤使用打包器，优先从这个分支维护者的 Releases 下载对应 Windows 架构的压缩包。 [兼容分支下载页](https://github.com/334456777/WeFlow/releases/latest) · [分支中文说明](https://github.com/334456777/WeFlow/blob/main/README.zh-CN.md)

### 导出后打包并导入手机

1. 按所选 WeFlow 版本的说明导出私聊。打包器需要会话索引 `sessions.json`，以及 `导出JSON/` 下按编号存放的 ChatLab 格式会话 JSON。保持导出时的目录结构。
2. Windows 上安装 Python 3.9 或更新版本，在 `desktop-importer/` 双击 `打开导入工具.cmd`。目录与默认位置不同时，可用以下命令明确指定自己的导出目录。

   ```powershell
   python -X utf8 -B .\weflow_importer.py --source "D:\你的微信导出目录" gui
   ```

3. 在本地网页勾选联系人，导出一个 `.wxreply.zip` 文件。把它传到手机，打开 App 首页的「导入聊天记录」，选择该文件。

这条导入链路面向微信私聊文本。打包器读取 WeFlow 已导出的文件；Android 端读取打包后的 ZIP。电脑负责导入和文件管理，日常咨询、起草和资料管理可直接在手机上完成。 [打包器详细用法](desktop-importer/README.md)

## 构建与测试

准备 JDK 17 或 21、Android SDK Platform 36 和 Build Tools 35.0.0。

```powershell
cd android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK 位于 `android/app/build/outputs/apk/debug/app-debug.apk`。`connectedDebugAndroidTest` 需要连接一台已授权调试的设备或启动模拟器。

| 路径 | 内容 |
| --- | --- |
| `android/` | Kotlin、Jetpack Compose 和 Room 构建的 Android App |
| `desktop-importer/` | 将 WeFlow 文本导出打包成 `.wxreply.zip` 的 Windows 工具和虚构测试样例 |

首次试用可以使用 [虚构示例包](desktop-importer/examples/two-contacts.wxreply.zip)。真实导出、手机备份、密钥和私人截图请存放在版本库之外。

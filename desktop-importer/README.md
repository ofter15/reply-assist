# WeFlow Windows 导入打包器

微信聊天记录由第三方项目 **WeFlow** 导出。本打包器读取导出的文件，生成供回复助手导入的 ZIP。请到各维护者自己的发布页下载导出程序。本打包器实际验证的是 `334456777` 维护的 Rust CLI 分支。 [WeFlow 原作者下载页](https://github.com/hicccc77/WeFlow/releases) · [兼容分支下载页](https://github.com/334456777/WeFlow/releases/latest)

需要 Windows、Python 3.9 或更新版本以及浏览器。工具使用 Python 标准库，界面通过本机回环地址运行。

## Windows 界面

1. 双击 [打开导入工具.cmd](打开导入工具.cmd)。如果浏览器没有自动打开，可以在浏览器中打开启动窗口显示的本机地址。
2. 搜索联系人显示名或导出编号。点击姓名可预览最近 15 条可导出的文本。勾选一个或多个联系人以加入导出。
3. 确认保存路径以 `.wxreply.zip` 结尾，点击「导出已选联系人」。完成后，页面显示保存路径、会话数、文本数和跳过的消息数。再次导出到同一路径时，请更换文件名。
4. 将生成的 `.wxreply.zip` 作为一个文件交给手机端导入。使用结束后，关闭启动窗口或按 `Ctrl+C`。

默认读取项目旁边 `微信聊天记录` 目录中的 `sessions.json` 和 `导出JSON/`。工具以只读方式打开源文件，保存路径须位于源目录之外。

## 导入 Antigravity 档案

在 Windows 界面选中联系人，在「针对化工作区」填 Antigravity 根目录。工具按去掉数字前缀后的目录名匹配联系人。若微信备注和档案名不同，可以在命令行用编号明确绑定。

```powershell
python -X utf8 -B .\weflow_importer.py export 7 -o .\profiles.wxreply.zip --profiles 'D:\示例档案' --profile '7=D:\示例档案\01_示例联系人'
```

档案包使用 v2。它导入 `01` 到 `04` 中的关系资料、备忘、语言习惯、样例和策略。可选的 `我的资料.md` 使用 `## 可聊的个人信息` 和 `## 说话习惯` 两个标题。没有该文件时，会尝试从根目录的通用引导词提取说话习惯。手机收到档案时会显示差异并保留已有的同名字段。原来的纯消息包仍使用 v1。

## 命令行

在 PowerShell 中进入 `desktop-importer`。如果电脑用 `py -3` 启动 Python，可用 `py -3` 替换下列命令开头的 `python`。

```powershell
# 对默认 WeFlow 目录做只读结构检查。输出仅含统计。
python -X utf8 -B .\weflow_importer.py check

# 使用虚构数据启动界面。
python -X utf8 -B .\weflow_importer.py --source .\examples\weflow gui

# 列出虚构联系人并预览编号 7。
python -X utf8 -B .\weflow_importer.py --source .\examples\weflow list
python -X utf8 -B .\weflow_importer.py --source .\examples\weflow preview 7 --limit 5

# 将两个联系人保存到一个包，输出目录须已存在。
python -X utf8 -B .\weflow_importer.py --source .\examples\weflow export 7 12 -o .\example-local.wxreply.zip
```

`list` 输出显示名，`preview` 在终端显示正文。可用 `--source` 指向其他 WeFlow 导出根目录。`export` 默认保护同名文件，只有显式传入 `--overwrite` 才会覆盖已有包。

## 字段和筛选

| WeFlow 输入 | v1 导入包 |
| --- | --- |
| `sessions.json` 的 `exportIndex` | 匹配 `导出JSON/` 下的数字文件名，支持补零 |
| `selfWxid` 和 `username` | `sourceAccountId` 和 `sourceConversationId`，共同标识工作区 |
| `displayName` | `displayName`，留空时使用会话 ID |
| `platformMessageId` | `sourceMessageId`，原样保留非空字符串，缺失或空字符串写为 JSON `null` |
| `sender`、`timestamp`、`content` | `senderId`、Unix 秒整数 `timestamp`、`text` |

打包器处理 ChatLab 0.0.2 微信私聊，导出双方发送的 `type: 0` 文本，保留原始正文与文件内消息顺序。它跳过非文本、空白正文和无效记录。选中的空会话仍有 manifest 工作区和一个空 JSONL 文件。每份包包含 UTF-8 `manifest.json` 和按工作区分开的 UTF-8 `messages/*.jsonl`。

[虚构示例包](examples/two-contacts.wxreply.zip)包含林岚、周舟两位虚构联系人。

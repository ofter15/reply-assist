# 回复助手 Android

应用包名 `com.replyassist`，使用 Kotlin、Jetpack Compose 和 Room。Android Studio 可直接打开 `android/`。命令行使用 JDK 17 或 21、Android SDK Platform 36 和 Build Tools 35.0.0。

```powershell
cd android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。连接已授权的测试设备后，可用 `.\gradlew.bat :app:connectedDebugAndroidTest` 执行 Room 导入测试。

本机的 Windows Gradle 测试进程无法从当前中文路径加载单测类。若遇到同样的 `ClassNotFoundException`，可把 `android/` 复制到纯 ASCII 路径，从副本运行上述命令。

## 合成样包

1. 把 `../desktop-importer/examples/two-contacts.wxreply.zip` 放到测试设备的下载目录。
2. 打开回复助手，用「导入聊天记录」选择样包，查看导入报告和联系人消息数。
3. 选一个联系人。在右上角「更多」中设置长期关系目标，也可以填写本次回复意图。
4. 从首页点「AI 建议」或「回复草稿」，选厂商、型号并保存该厂商的 API Key。在聊天底部粘贴虚构消息或选择测试截图，然后点「生成」。
5. 在草稿气泡里编辑或复制回复。返回联系人列表并重复导入样包，应显示重复消息数，工作区里已保存的目标和草稿应仍可读。

聊天底部的「问 AI」可以直接询问怎么开启话题或继续追问。App 在本地检索当前联系人的已导入历史，选取近期消息、双方消息和话题相关片段。聊天页会显示导入总数与最近一次成功请求参考的历史条数。

要分析整段记录，在「问 AI 的历史范围」选「全部历史」。下一次点击「问 AI」会将当前联系人已导入的全部文本按时间顺序发给当前模型，界面会显示这次读取的条数。

## 导入和存储

- 按 `sourceAccountId` 和 `sourceConversationId` 的组合定位工作区。已有工作区的显示名可随导入更新。关系目标、草稿和历史消息由 Room 本地保存。本次意图和粘贴内容随本次工作区编辑结束而清空。
- 首页可手动新增联系人。联系人菜单里的删除操作会同时移除该工作区在手机上的历史、关系目标和草稿，需要在确认框中确认。
- 原始消息 ID 在所属工作区内去重。ID 为 JSON null 时，以发送者、秒级时间、正文及相同记录在单个文件中的出现序号识别消息。由于 v1 在此情况下没有原始 ID，不同导出中完全相同的记录只能按出现次数合并。
- 无效 JSONL 行会显示工作区序号和行号。若某个消息文件缺失、不可读或 ZIP 校验失败，该工作区的导入事务会回滚，可读取的其他工作区继续处理。无效清单在写入数据库前整包拒绝。
- 单个压缩包上限 256 MiB，解压后的包内容上限 1 GiB，单个消息文件上限 256 MiB，单行 JSONL 上限 1 MiB。系统选择器授予的文件通过应用私有缓存读取，导入结束后删除临时副本。

## 模型接线

默认使用 DeepSeek 的 `deepseek-flash`。用户可选 DeepSeek、阿里云百炼、Google Gemini 或火山方舟，选择预设或者填写型号 ID。Gemini 使用 Google AI Studio 提供的 API Key，百炼使用相应地域的 API 地址与 Key。密钥由 Android Keystore 加密，各厂商分别保存在本机。所选图片在手机上转换为 JPEG，由支持图片的当前模型处理。

模型源码位于 `app/src/main/java/com/replyassist/reply/`。可加 `-PreplyAssist.cloudProviders=true` 编译可选的 Firebase Gemini 源码。具体服务初始化和数据来源标记见模型目录的 `INTEGRATION.md`。

## 手机管家

在联系人首页点「管家」。Gemini 检测会从手机访问 Google 的模型列表接口，区分域名解析、连接、密钥、配额和型号问题。可以就地配置 Gemini、打开系统网络设置，或手动切换到检测到的型号。管家问答固定使用 DeepSeek，仅附上必要的检测状态。

「文件管理」可以通过手机系统文件选择器导入兼容 ZIP，或导出含联系人、已导入文本、关系目标和草稿的备份。恢复会合并消息，并为新工作区恢复目标和草稿。各厂商的 API Key 保存在手机的加密凭据存储中。

# Novel Inlay 0.9.1

An IntelliJ Platform plugin for reading TXT, EPUB, MOBI, AZW3, FB2, and RTF books beside the caret without modifying source code. Includes a local bookshelf, chapter navigation, manual or timed paging, persistent reading progress, and Z-Library EAPI integration.

在 Android Studio / IntelliJ IDEA 光标上方，以注释样式阅读本地或 Z-Library 的 TXT / EPUB / MOBI / AZW3 / FB2 / RTF 书籍。文字由编辑器 Block Inlay 绘制，不进入 Document、源文件、剪贴板代码或 Git diff。

## 安装和使用

1. Android Studio / IntelliJ IDEA → **Settings / Preferences → Plugins → 齿轮 → Install Plugin from Disk…**。
2. 选择 `dist/novel-inlay-0.9.1.zip`，按 IDE 提示重启。
3. 打开项目和代码文件，在 **Tools → Novel Inlay → 导入本地书籍…** 选择 TXT / EPUB / MOBI / AZW / AZW3 / PRC / FB2 / FB2.ZIP / RTF 书籍；或通过 **Tools → Novel Inlay → Z-Library 账号登录…** 与 **搜索并下载 Z-Library 书籍…** 获取书籍。可先用附带的 `sample.txt`；构建测试还会生成原创 EPUB 示例 `build/sample.epub`。
4. 点击代码，小说就会出现在主光标上方；默认每 8 秒自动前进一页。
5. **Tools → Novel Inlay → 设置翻段间隔…** 可输入 **1–3600 秒**的整数。修改后重新计时，不会把手动模式切回自动。
6. **Tools → Novel Inlay → 切换为手动翻段（点击小说）** 会停止自动翻段。当只显示 1 行正文时，**左键单击小说**即可下翻；当设置显示 2 行及以上正文时，**点击第一行上翻一页、点击最后一行（或底部进度行）下翻一页**，点击中间行不翻页。想恢复轮播，选择 **开启自动翻段**。
7. **Tools → Novel Inlay → 选择章节…** 打开章节目录，输入章节号或标题可筛选，点击或按回车跳转；列表默认选中当前章节。
8. **Tools → Novel Inlay → 设置显示行数…** 可设置一次显示 **1–10 行正文**（默认 1 行），另外显示一行进度提示。设置立即生效；书尾剩余不足时只显示剩余行。
9. **Tools → Novel Inlay → 关闭小说显示**（或直接**右键单击小说显示区域**）可立即隐藏小说并停止计时（右键直接关闭，不再弹出菜单）。之后通过菜单 **Tools → Novel Inlay → 开启小说显示** 从原位置继续；关闭状态会记忆，重启不会自动弹出小说。主动导入书籍会重新开启显示。
10. 自动模式下左键点击也会按首行上翻 / 末行下翻（单行直接下翻）立即翻页，并重新计时。可在 IDE 的 Keymap 中搜索 `NovelInlay`，自行绑定翻页、开关显示或章节跳转等快捷键。

手动模式保留当前文字，便于慢读；一次点击前进一页（当前设置的正文行数），不向代码插入换行。读到最后一段自动停止，不从头循环。没有增加字体设置。

从 0.1.0–0.9.0 升级时，在 **Install Plugin from Disk…** 中直接选择 0.9.1 安装包并重启 IDE；插件 ID 与数据位置不变，原有小说及进度保留。原来的“暂停”状态对应手动模式；已有间隔设置保留，未设置时默认 8 秒。模式与间隔会保存，重新导入小说也保持当前选择。

## 我的书架

选择 **Tools → Novel Inlay → 我的书架…** 打开书架管理窗口：当前正在阅读的书排在最前面，支持实时输入书名筛选、查看各本书籍的阅读进度、双击或点击“打开阅读”切换书籍，也可以点击左下角“删除所选”（或按 `Delete` / `Backspace` 键）在确认后删除不再需要的书籍缓存与阅读进度（不影响原始文件）。

每本书分别记忆段落和段内位置，来回切换不必从头翻。切换会重新开启小说显示，自动 / 手动模式、行数和间隔保持原设置。相同内容重复导入只保留一份缓存；不同内容保留为不同书籍。书架从插件缓存读取，原始文件移动或删除后仍能切换，全程无需联网。

升级后会自动发现旧缓存。旧版只保存最后阅读书籍的书名，其他旧缓存使用“旧缓存 + 编号 + 正文开头”帮助辨认；打开后继续原有进度。从此版本开始保存所有成功导入书籍的名字。已丢失的缓存不列出，损坏的缓存打开时会报错并保留当前书及进度。

## 多格式本地导入（EPUB / MOBI / AZW3 / FB2 / RTF / TXT）

除原有 TXT（含编码预览与检测）和无 DRM 文字型 EPUB 2 / EPUB 3 外，现已支持 Z-Library 常见的纯文本电子书格式（本地导入与在线下载共用同一套解析引擎）：

- **EPUB（`.epub`）**：按 OPF spine 顺序读取正文，优先读取 EPUB 3 导航目录或 EPUB 2 NCX 目录及片段锚点，无目录时回退至 h1–h6 标题。限制文件 ≤ 50 MiB，单个 XML/XHTML ≤ 8 MiB，累计解压 ≤ 40 MiB，提取正文 ≤ 20 MiB。
- **MOBI / AZW / AZW3 / PRC（`.mobi` / `.azw` / `.azw3` / `.prc`）**：支持未加密、无压缩或 PalmDOC LZ77 压缩的 PalmDB / MOBI / KF8（FDST Flow 0）电子书，自动解析 EXTH 标题与 h1–h6 章节；不支持 DRM 加密或 HuffCDIC 压缩格式，文件限 50 MiB。
- **FB2（`.fb2` / `.fb2.zip`）**：支持 FictionBook 2.0 XML 及单文件 ZIP 压缩包，提取 `<book-title>` 与 `<section>/<title>` 章节目录，自动跳过 `<binary>` 图片数据与附属脚注 `body`，文件限 50 MiB（XML ≤ 20 MiB）。
- **RTF（`.rtf`）**：支持常见文字型 RTF，兼容 `\ansicpg936`（GBK）/ `950`（Big5）/ `65001`（UTF-8）/ `1252` 与 `\uN` Unicode 转义，自动跳过字体表/样式表/图片等非正文区，文件限 50 MiB。
- **不支持的格式**：PDF、DJVU、扫描版图片书以及带 DRM 加密的书籍均不支持。

以上所有格式均全程离线解析，不执行脚本、不访问外部 DTD、不向磁盘解压内部资源；导入后统一转为纯文本与章节索引缓存，移动或删除原文件仍可续读。

## Z-Library 账号登录、校验与搜索下载

参考 [heartleo/zlib](https://github.com/heartleo/zlib) 的 EAPI 协议实现，已移除原有网络小说站书源：

1. 选择 **Tools → Novel Inlay → Z-Library 账号登录…**（首次直接点击搜索也会自动引导登录）。
2. 选择内置镜像域名或输入个人专属 HTTPS 域名，支持两种登录方式：
   - **邮箱密码登录**：通过 `/eapi/user/login` 换取会话凭据（不保存明文密码）。
   - **凭据 / Cookie 登录**：直接填写 `remix_userid` / `remix_userkey`，或粘贴浏览器导出的 Cookie / Netscape `cookies.txt` 一键提取（当账号受限于 `/eapi/user/login` 风控时推荐使用此方式）。
3. 提交后立即请求 `/eapi/user/profile` 进行账号与会话有效性校验，并展示账号名与今日下载配额；校验通过后仅将 `remix_userid` / `remix_userkey` 安全存入 IDE `PasswordSafe`（不写入明文配置文件）。后续可在登录窗口随时点击 **校验当前凭据** 或 **退出登录**。
4. 选择 **Tools → Novel Inlay → 搜索并下载 Z-Library 书籍…**，在同一窗口内输入书名、作者或 ISBN（1–100 字）并按格式筛选（全部格式 / EPUB / TXT / MOBI / AZW3 / FB2 / RTF），直接在列表查看搜索结果，选中后点击“下载并阅读”或双击条目即可下载导入。
5. 后台自动调用 `/eapi/book/{id}/{hash}/file` 获取直链并下载导入；下载跳转到外部 CDN 时会自动剥离 `Cookie` 与 `remix-*` 凭据，且所有请求遵循 IDE 代理设置（`ProxySelector`）。单文件下载上限 50 MiB，可随时在 IDE 后台任务中取消。

## 章节识别

导入时识别独占一行、不超过 80 字符的常见标题：`第一章`、`第 123 章 标题`、`第１２３章`、`正文 第一章`、`Chapter 1`，以及序章、楔子、尾声、后记等。中文编号支持章 / 节 / 回 / 卷 / 部 / 篇。章节只建立索引，不改写 TXT 或原有分段，因此旧版阅读进度仍有效。

没有识别到章节时会提示原因，正常阅读和进度保存不受影响。自定义标题格式可能漏识别，正文里的短行或文件自带目录可能被识别为章节；同名章节按原文件顺序分别列出。

## 显示与阅读进度

- 内容跟随主光标，最多约 250 毫秒更新；在多个编辑器之间切换时只保留一处显示。
- 使用 IDE 注释颜色和编辑器字号，中文缺字时使用系统逻辑字体回退。保留原来的 48 个 Unicode 码点分段作为进度索引，再按编辑器可见宽度换行；一页最多显示设定的正文行数，翻页连续读取，不截掉剩余文字。
- 只有 IDE 在前台、代码编辑器有焦点、整段文字可见时才累计自动翻段时间。打开菜单、切到终端、切出 IDE 或把文字滚出视野时停止计时。
- 每本书按内容 SHA-256 保存进度；重新导入相同内容可续读。书名改变不影响识别，内容改变则作为另一本书。
- 保存当前段落和段内字符位置，重启后从这一页开头继续。调整行数或窗口宽度不会重置位置。进度使用 IDE 的本地设置持久化机制，在 IDE 保存设置及正常退出时落盘；强制结束进程可能回退到最近一次保存。
- 导入会保存一份本地缓存，原 TXT 移动或删除后仍可续读；仅主动搜索或下载时联网，本地导入与阅读无需联网。小说与进度不写进项目目录。

TXT 导入时会打开编码预览窗口：后台验证完整文件，显示前 4000 个字符；确认文字正常后点“导入”。可选择自动识别、UTF-8、GB18030、GBK、Big5、Big5-HKSCS、UTF-16LE/BE、UTF-32LE/BE 或 Windows-1252。切换编码会重新预览，错误编码或损坏字符不会被静默替换。

自动识别优先使用 BOM，其次根据字节特征判断部分无 BOM 的 UTF-16/32，再尝试 UTF-8、GB18030 和 Big5-HKSCS。Big5 与 GBK、无 BOM 的纯中文 UTF-16 可能有歧义；繁体乱码时请手选 Big5/Big5-HKSCS，简体可试 GB18030，无 BOM Unicode 可手选对应字节序。无法保证所有 TXT 都能自动判断准确。带 BOM 的文件必须选择自动识别或匹配的编码。

兼容分页符 FF、垂直制表 VT、NEL 换行以及文件末尾的 DOS EOF 标记；其他非文本控制字符仍会报错。原文件和转换后的 UTF-8 正文均限 20 MiB，超限时需拆分。导入不修改原文件；缓存统一保存为 UTF-8，重启无需再次选择编码。同一正文以不同编码导入时可复用阅读进度；如果旧版已经将乱码缓存为另一本书，正确解码后的内容会有不同的编号。

在当前 macOS Android Studio 2024.3.2 中，本地数据位于 IDE 配置目录：

```text
~/Library/Application Support/Google/AndroidStudio2024.3.2/options/novel-inlay.xml
~/Library/Application Support/Google/AndroidStudio2024.3.2/novel-inlay/books/
```

小说缓存按书保留。卸载插件不会自动删除阅读数据；需要彻底清除时，退出 IDE 后删除上述插件专属文件 / 目录。没有启用 Settings Sync 同步。

## 兼容范围

最低要求 **IntelliJ IDEA 2024.3 / IntelliJ Platform 243**，上限为 **2026.3.x / 263.***。Android Studio 按 About 中的底层平台 Build 判断，不直接按产品年份判断。交付包使用本机 DevEco Studio 的 IntelliJ Platform 243 SDK 和 JBR 25 构建，保持 Java 21 字节码（`--release 21`），基线不随上限一起提高。

0.9.1 改善 TXT 编码导入，保留 EPUB 功能和 243–263 的兼容范围。高版本可能删除或修改平台 API，因此每次扩大上限都应运行官方 Plugin Verifier，不能仅凭版本号承诺兼容。

0.9.1 验证结果：

- Android Studio（AI-263.7307.200.2631.16922150）：Plugin Verifier 1.411 离线检查结果为 `Compatible`；隔离 IDE 的 TXT / EPUB 导入、Big5 编码预览与快速切换、错误编码阻止导入、书架切换、真实编辑器 Inlay、翻页、章节跳转、显示设置、源文件完整性和两个进程间的进度恢复测试通过。
- IntelliJ IDEA 2026.2.5（IU-262.12573.28）：同一交付包的 Plugin Verifier 1.411 离线检查结果为 `Compatible`。
- TXT 编码（BOM、无 BOM、手选 Big5/HKSCS、UTF-16/32、Windows-1252）、异常字符、编码无关的内容编号、文本、分页、计时、书架、本地 HTTP 搜索 / 下载和 EPUB 2/3 解析测试通过；EPUB 测试覆盖阅读顺序、书名、目录锚点、章节缓存、无目录回退、字符实体、损坏 / 超限 / 加密输入、路径与 XML 处理及取消；交付包不含测试入口。此次未运行前台 GUI 自动化或线上小说网站测试。
- 使用 DevEco Studio 243 SDK 编译通过；Verifier 将其 `DS` 产品代码识别为 DataSpell，无法识别其核心插件，因此本次没有完成 243 的 Verifier 复验。以下旧版验证记录不代表本次交付包在这些 IDE 上重新完成验收。

此前版本的验证记录：

- Android Studio 2024.3.2（243.26053.27.2432.13536105）：Plugin Verifier 通过，隔离 IDE 的导入、编辑器 Inlay、书架切换和重启恢复测试通过。
- WebStorm 2025.1.5（251.28293.17）、CLion 2025.1.5.1（251.28293.43）：Plugin Verifier 通过。WebStorm 隔离启动测试因没有测试环境许可证而未完成。

- IntelliJ IDEA 2026.2.3（262.10968.63）：Plugin Verifier 1.410 离线检查完整官方发行包通过，使用该发行包的 JBR 25 作为验证运行库；未在此版本运行 GUI 测试。

二进制兼容检查不能替代完整界面操作验收，未逐个测试范围内所有 IDE、操作系统和补丁版本。

## 构建和测试

没有新增运行时依赖，直接使用已安装 Android Studio 的 JDK 和 SDK JAR；不需要 Gradle 或联网下载。

```bash
bash build.sh
python3 smoke-test.py
# EPUB 导入、书架切换、章节与重启恢复（使用独立沙箱）
python3 smoke-test.py --epub
# 编码预览、Big5 导入与重启恢复
python3 smoke-test.py --big5
# 可选：打开独立测试窗口，约半分钟检查真实计时、焦点与绘制。
python3 smoke-test.py --gui
```

默认 IDE 目录为 `/Applications/Android Studio.app/Contents`。自定义 SDK / 测试 IDE 安装位置可通过 `ANDROID_STUDIO_HOME` 指定；若 IDE 自带 JBR 缺少 `jar` 等构建工具，可通过 `JAVA_HOME` 指定完整 JDK 21 或更高版本。构建显式禁用不需要的注解处理，避免加载 IDE 附带的处理器。构建和测试脚本目前在 macOS 上验证。

跨版本测试可用 `NOVEL_BUILD_IDE_HOME` 指定最低支持版本的 SDK，`ANDROID_STUDIO_HOME` 指定待测试的新 IDE；测试脚本会用前者构建，再将同一二进制装入后者的隔离环境。例如：

```bash
JAVA_HOME="/Users/yourname/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
NOVEL_BUILD_IDE_HOME="/Applications/DevEco-Studio.app/Contents" \
ANDROID_STUDIO_HOME="/Users/yourname/Applications/Android Studio.app/Contents" \
python3 smoke-test.py --epub
```

`build.sh` 编译插件并运行文本核心和本地 HTTP 服务测试，覆盖书架扫描、重复导入、旧缓存名称恢复、缓存完整性、两本书之间的精确位置切换及重启后的书名保存，以及书名与作者联合筛选、作者全名匹配、完整书名排序、单项搜索、限频提示、GBK 搜索表单、结果书名与作者、HTML 实体、去重、无结果 / 异常页面、链接校验、会话重试、跳转边界、下载内容解析、HTML / 超限 / HTTP 错误拒绝和取消。`smoke-test.py` 将测试入口仅加入隔离测试包，使用 `build/smoke/` 下独立的 config、system、plugins、log，不安装到日常 IDE，也不打开用户项目。交付 ZIP 不包含测试入口。

核心测试覆盖 1/2/5/10 行分页、宽窄窗口、连续翻页不丢字、Unicode 边界、上一页定位、章节识别、章节偏移、无章节与同名标题，以及计时资格、暂停 / 恢复、休眠不跳段、编码、空文件 / 非文本 / 超限拒绝、Unicode 分段不丢字、边界进度、缓存读回以及源 TXT 不变。IDE 测试覆盖加载、菜单注册、真实 Block Inlay、光标位置变化、Document 文本和修改标记不变、释放清理、章节跳转、无效选择保护、立即关闭与重新开启、行数改变与高度变化、设置序列化与两个进程间章节内进度的恢复。

可选 GUI 测试会把独立窗口带到前台，期间请勿使用键鼠或切换窗口。它检查实际计时、暂停、焦点离开和中文绘制；共享桌面的焦点变化可能使它失败。开发时已观察到中文绘制、光标跟随、自动翻段和暂停成功，但整套 GUI 自动化未稳定通过；不代表已经完成完整项目中的人工交互验收。

![真实 Android Studio 编辑器组件中的插件显示](preview.png)

截图来自隔离测试窗口，使用 Android Studio 自带编辑器组件；不是完整项目窗口截图。

## 实现依据

- [JetBrains：EditorCustomElementRenderer（243 源码）](https://raw.githubusercontent.com/JetBrains/intellij-community/idea/243.26053.27/platform/editor-ui-api/src/com/intellij/openapi/editor/EditorCustomElementRenderer.java)
- [JetBrains：Persisting State of Components](https://plugins.jetbrains.com/docs/intellij/persisting-state-of-components.html)
- [W3C：EPUB 3.3](https://www.w3.org/TR/epub-33/)
- [JetBrains：Plugin Compatibility](https://plugins.jetbrains.com/docs/intellij/plugin-compatibility.html)

## 开源许可

本项目采用 [Apache License 2.0](LICENSE)。源码仓库：[datouggg/missNovel](https://github.com/datouggg/missNovel)。

许可证适用于本项目代码及随附的原创示例，不授予第三方小说内容的使用权。在线搜索和下载依赖第三方网站，其可用性与内容授权需由使用者另行确认。

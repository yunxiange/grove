# Grove · 墨与纸

**把 GitHub 仓库变成一座随身的纸面图书馆。**

面向习惯用 GitHub 沉淀知识库、读书笔记、研究文档与电子书的阅读者。用暖白纸面、紧凑排版和极简导航，将 Markdown 笔记、图表公式、表格与数百 MB 电子书原件统一收进一个克制的 Android 阅读器。

**Android 8.0+ · Kotlin + Jetpack Compose · 正式版 0.6.0**

<p align="center">
  <img src="docs/screenshots/overview.png" width="900" alt="Grove 产品界面：收藏搜索、最近访问、发现和个人页，四张实际页面叠放展示">
</p>

<sub>实际 Compose 页面，使用示例数据在 Robolectric 原生图形模式下渲染。图片预览已在 Android 14 真机验证，完整验证范围见开发指南。</sub>

## 为什么是 Grove

市面上的 GitHub 客户端大多面向代码评审与 Issue 协作，看长文、翻知识库和读电子书都很累。Grove 只专注一件事——**安静、顺手地阅读 GitHub 上的知识资产**：

- **纸面阅读体验**：纸白 / 暖纸双色纸面、衬线标题与紧凑版式、专注阅读模式；自动排版封面书架、适宽表格、KaTeX 数学公式、Mermaid 图表与源码高亮，阅读进度与书签自动保存在本机。
- **笔记与大体积电子书一体化**：原生支持未加密 **EPUB 2 / 3、MOBI、AZW3（KF8）与 PDF**；支持直接点击 Markdown 中的 **GitHub Release 附件链接**（含私有仓库），突破 Contents API 的 100 MB 单文件限制，流式下载、断点续传、后台与熄屏续跑。
- **离线书架与精细化存储**：已下载电子书独立保存在应用私有目录并自动提取真实书名，在「我的 → 已下载书籍」即可按最近阅读或体积排序、**无网秒开**、单本删除；缓存管理将**已下载书籍、未完成下载与临时缓存**分层统计与清理，清缓存不误删书籍。
- **本地解析、克制隐私**：Markdown、Mermaid、KaTeX、Excel 与 MOBI 解析器全部随 APK 离线打包，不经过第三方文档服务；GitHub App Device Flow 最小权限授权（内容与 Issues 只读，仅 Star 可写），令牌由 Android Keystore 加密，下载重定向绝不转发凭据，退出账号自动清除该账号本机私库书籍。

## 核心能力一览

| 场景 | 能力 |
| :--- | :--- |
| **知识库与文档** | 默认直达 README；目录导航、字号、纸色、专注阅读与回到顶部；底部快捷文件面板（支持目录筛选与按需搜索）；右上角切换分支与只读 Issues |
| **电子书与 PDF** | EPUB 2 / 3、MOBI、AZW3（KF8）左右滑动切章、目录、本章与全书进度；PDF 分页、细步缩放（100%–300%）与页码持久化；支持仓库内及 GitHub Release 大文件（含私有仓 >100 MB） |
| **离线与存储管理** | 「我的 → 已下载书籍」支持离线直开、按最近阅读 / 体积排序与单本删除；「设置 → 缓存管理」按已下载书籍、未完成下载（`.part`）、临时缓存三类独立清理 |
| **图表与附件** | 图片缩放与长按保存、SVG 预览 / 源码切换、Excel / CSV 多工作表预览；封面书架自动网格排版 |
| **收藏、足迹与发现** | 底部四导航各自独立保留阅读会话；访问记录支持置顶、排序与移除；GitHub Star 管理与全量 Star 搜索；带路径展开的本机文档书签；按领域 / 语言浏览与搜索发现 |

## 下载与安装

- [下载 Android APK · v0.6.0](https://github.com/yunxiange/grove/releases/download/v0.6.0/Grove-0.6.0.apk)
- [版本说明与附件](https://github.com/yunxiange/grove/releases/tag/v0.6.0) · [SHA-256 校验文件](https://github.com/yunxiange/grove/releases/download/v0.6.0/Grove-0.6.0-SHA256.txt)

提供不可调试的 Release APK，支持 Android 8.0+。为兼容已有安装，沿用此前版本的开发签名证书，可直接覆盖升级并保留账号、书签、足迹和偏好（这与应用商店专用发布签名不同；目前仅在 GitHub 发布，尚未上架应用商店）。

## 本地构建

需要 **JDK 17+（推荐 JDK 21）、Android SDK 35、Build Tools 35.0.0**。用 Android Studio 打开项目，或配置好 `JAVA_HOME` 与 Android SDK 后执行：

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`。阅读器前端资源已打包进工程，常规 Android 构建无需 Node.js。

修改 `reader/src/` 时，需要 Node.js 22.12+，在 `reader/` 内执行 `npm ci && npm test && npm run build`。

- [开发指南：构建、GitHub 授权、文件预览与测试](docs/development.md)
- [界面图来源与叠放布局](docs/screenshots/README.md)

## 权限、安全与边界

- **零配置登录与最小权限**：普通用户无需自建 GitHub App 或填写 Client ID。工程内置公开 Client ID 与 App slug，APK 不含私钥或 Client Secret；仅申请内容 / Issues / 元数据只读与 Starring 读写权限，私有仓库仅在用户与应用均获准访问时可读。
- **本机数据边界**：书签、阅读进度和偏好保存在本机，暂不支持跨设备同步；已下载电子书仅保存在当前账号的 Grove 私有目录，退出或切换账号时自动清除。
- **格式与平台边界**：匿名访问受 GitHub API 额度限制；电子书仅支持未加密文件，不支持 DRM 与 KFX，全书进度为估算值；后台下载不保证系统强制杀进程后的自动续跑，重新打开同版本文件可断点续传。完整技术边界与验证记录见 [开发指南](docs/development.md#文件预览)。

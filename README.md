# 笔记 · note

面向 Android 平板的原生手写笔记应用。Kotlin、Compose、Android Canvas、Room、PdfRenderer、PDFBox 和 WorkManager。界面采用暖白纸色 `#F6F4EF`，本地功能无需账号。

## 运行

用 Android Studio 打开仓库根目录，选择 JDK 17、Android SDK 35 和 Build Tools 35.0.0。命令行下设置 `ANDROID_HOME` 后运行

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

最低 Android 8.0（API 26），应用 ID 为 `cn.paperink.note`。调试包用于试用，发布时需要自己的正式签名。卸载会删除本地数据库，请先导出重要笔记。

## 在平板上使用

- 资料库右上角可创建文件夹和笔记，或导入 PDF、PPT、PPTX 及图片。长按条目或点「…」管理。搜索覆盖名称、目录、书签和文本框，不包含手写识别。
- 默认手写笔写字、手指浏览。无笔设备点工具栏手指图标开启手写，双指平移缩放。停笔约 440 毫秒可规整直线、矩形、圆和箭头。阅读模式禁止画布编辑。
- 点常用笔切换，再点编辑粗细、颜色和不透明度。长按拖动可排序。再次点橡皮擦进入整笔、局部及仅荧光笔设置。
- 套索圈选或点选对象，在已选笔迹或对象上按住拖动。可跨分屏移动，或先复制、激活另一侧再粘贴。选中图片可裁剪，选中文字可修改字号、粗体与底色。
- 「页面」打开缩略图与目录。长按拖动排序，选中多页后可复制或删除。点击缩略图跳页。纸张设置可整本应用，替换 PDF 或图片底图时须显式选择替换，保留原有墨迹。
- 「分屏」选择同一本或另一本，拖动中线调宽度。点击一侧切换当前操作目标。书本图标可切换竖向连续、横向翻页、双页并排，设置封面单显和适配方式。上箭头收起工具栏。
- 「… → 导出」可保存当前页或整本 PDF、PNG 长图。PDF 保留笔迹的视觉效果，重新导入后作为底图，不能恢复原来的逐笔编辑状态。

## Google Drive 配置

1. 在 Google Cloud 项目启用 Drive API，配置 OAuth 同意屏幕。创建 Android OAuth 客户端，填入包名 `cn.paperink.note` 和实际签名证书的 SHA-1，使用 `./gradlew :app:signingReport` 查看。测试模式下添加测试账号。正式分发涉及受限的 `drive.readonly` 权限，需按 Google 要求完成验证。
2. 在有 Google Play 服务的平板打开「设置 → 云同步」。默认根目录为 `PaperInk`，可改成多层相对路径。授权后所有本地笔记都会自动上传。没有配置 OAuth 时可正常离线使用。
3. 在外部 AI 工具中读取 `PaperInk/01_Handwritten/` 下的 PDF，将整理后的 PDF 写到 `PaperInk/02_Polished/`。应用下次打开、每小时调度或手动同步时会拉取。后台时机受网络和系统省电限制。精排版出现在「精排回传」中，保留旧版及批注。
4. 授权采用 Google Identity Services。应用使用 `drive.file` 管理自己创建的文件，使用 `drive.readonly` 读取其他程序生成的回传 PDF。令牌不存入 Room。解除本机绑定会停止后续同步，已上传的文件保留。可在 Google 账户中另行撤销授权。

## 已知边界

- 本地 PPTX 转换覆盖常规文字、图片和部分形状。旧版 PPT 按幻灯片提取可读文字后重排。动画、图表、复杂母版、嵌入对象和二进制 PPT 图片不能保证还原。需要精确保版时请导入由演示软件导出的 PDF。加密文档应先解密。
- 云端双向流程是上传手写 PDF、下载外部精排 PDF。没有内置 AI、实时协同或跨设备逐笔合并。WebDAV 和 OneDrive 只预留接口。回收站操作不会删除网盘文件。
- 压感、书写延迟、防误触效果和百页大文件内存峰值取决于平板及文件。自动化测试包括模拟笔事件，不能代替真机测量。超长 PNG 也可能超过其他看图应用的解码限制。

[架构、数据表、关键代码与三阶段路线图](docs/architecture.md)

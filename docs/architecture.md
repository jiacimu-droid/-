# 笔记的架构与交付路线

## 分层与数据流

| 层 | 实现入口 | 职责 |
| --- | --- | --- |
| 应用 | [MainActivity 与 Session](../app/src/main/java/cn/paperink/note/MainActivity.kt) | 系统文件选择器、编辑会话、前台同步触发、横竖屏窗口变化 |
| Compose | [Library](../app/src/main/java/cn/paperink/note/ui/Library.kt)、[Editor](../app/src/main/java/cn/paperink/note/ui/Editor.kt)、[Pages](../app/src/main/java/cn/paperink/note/ui/Pages.kt)、[Tools](../app/src/main/java/cn/paperink/note/ui/Tools.kt) | 资料库、双开容器、缩略图网格、笔盒及选区操作 |
| 书写 | [BookView](../app/src/main/java/cn/paperink/note/ink/BookView.kt)、[Desk](../app/src/main/java/cn/paperink/note/ink/Desk.kt)、[Geometry](../app/src/main/java/cn/paperink/note/ink/Geometry.kt)、[Painting](../app/src/main/java/cn/paperink/note/ink/Painting.kt) | 原始笔事件、变换、翻页、形状识别、笔刷轮廓、底纹和绘制 |
| 本地 | [Schema](../app/src/main/java/cn/paperink/note/data/Schema.kt)、[Store](../app/src/main/java/cn/paperink/note/data/Store.kt) | Room、串行写队列、事务、撤销及重做 |
| 文件 | [Media](../app/src/main/java/cn/paperink/note/io/Media.kt)、[Slides](../app/src/main/java/cn/paperink/note/io/Slides.kt)、[Export](../app/src/main/java/cn/paperink/note/io/Export.kt) | PDF 目录、图像采样、幻灯片转换、矢量 PDF 与流式长图 |
| 云端 | [DriveSettings](../app/src/main/java/cn/paperink/note/ui/DriveSettings.kt)、[DriveJobs](../app/src/main/java/cn/paperink/note/sync/DriveJobs.kt)、[Cloud](../app/src/main/java/cn/paperink/note/sync/Cloud.kt) | OAuth、WorkManager、同步状态机和 Google Drive v3 |

## Room 与文件

数据库为应用私有目录下的 `databases/paper.db`，完整的 [Room v1 schema](../app/schemas/cn.paperink.note.data.PaperDb/1.json) 随代码提交。

| 表 | 关键字段 | 约束与行为 |
| --- | --- | --- |
| entries | id、parent、folder、name、cover、favorite、pinned、deleted、lastPage、rev、remoteSource、sourceVersion、unread | 文件夹与笔记共享树。移动前检测环，软删除隐藏子树，保留子项原有删除时间。rev 仅用于内容和路径版本 |
| pages | id、book、pos、w、h、paper、pattern、background、pdfIndex、outline、bookmark | 按 book 和 pos 查询。页 ID 与顺序分离，排序不改墨迹外键。逻辑单位为 PDF 点，A4 为 595 × 842 |
| marks | id、page、z、kind、brush、color、width、opacity、points、holes、x、y、scale、angle、payload | 按页、层级读取。图片存本地资源键和裁剪比例，文字存内容与排版参数。局部擦除蒙版随对象一起变换 |
| pens | id、pos、brush、width、color、opacity | 拖动排序或编辑时在一个事务内写回，当前笔 ID 留在偏好设置中 |
| sync | book、sent、remote、stage、error、account | 每本独立记录远端 ID、已上传版本和账号目录。失败可以重试 |

- 导入文件通过系统选择器复制到 `files/assets/<UUID>`，同一 PDF 的各页及其副本共用源文件。没有全盘读写权限。临时 PDF 在缓存目录生成，离开导出流程后删除。重启后清理已无引用且超过一天的资源。
- points 采用小端序，每点包含 x、y、pressure 三个 Float32 和相对毫秒 Int32，共 16 字节。长笔画分段写入。holes 沿用相同布局，后两列为局部直径和擦除路径序号。平移、缩放、旋转不重写采样点。
- 编辑操作以 before、after 两个差量表达。Store 按接收顺序执行 Room 事务，同时更新涉及笔记的 rev。提交后通知两侧画布。跨本移动是单个可撤销命令。撤销历史限本次编辑会话，批量删页将 pos 设为负值，撤销时恢复索引，退出会话或重启后清理。复制由 SQLite 直接完成，避免一次加载多页笔迹。最多 100 步，按约 24 MiB 回收旧命令。

## 画布、分屏与导出

1. 两个 AndroidView 各持有一个 BookView。分隔条以 20% 到 80% 的权重调整宽度。每个 Pane 保存独立页 ID、适配方式、缩放和浏览模式。双页模式按奇偶组页，封面单显时从第二页开始配对。跨页墨迹分段存到对应页。
2. 按指针 ID 追踪笔尖和笔尾。优先请求无缓冲分发，消费 MotionEvent 历史采样，使用压力、速度及上一点宽度构造连续轮廓。按下至抬起期间不对每个点重新组合 Compose。Android 10 及以上在硬件绘制时用 RenderNode 复用落笔前的静态画面。取消事件不提交笔迹。
3. 屏幕坐标先减去当前平移，再除以适配比例与用户缩放乘积，最后减去所属纸张左上角。选区移动到另一侧时先换到屏幕坐标，再应用目标视口的逆变换。局部擦除在对象原坐标内存储，整笔擦除直接删除对象。
4. 每侧只装载可见页的笔迹。PDF 先画低清预览，再用 PdfRenderer 请求可见的 640 像素分块。最多保留三个 PDF 渲染器，位图缓存按字节限制为堆上限的约七分之一，最多 72 MiB。图片降采样，缩略图限制并发。
5. 导出 PDF 时将源 PDF 页面导入为 Form XObject，补偿裁切框和旋转，叠加普通墨迹矢量路径。复杂混排页使用单页 Android PdfDocument 生成叠加层，PDFBox 用磁盘临时流汇总并重建目录。长图按 2048 像素宽、384 行一条压缩为 PNG，内存不随长图总高度线性增长。

## 同步状态机

本地事务到达 DIRTY 后，WorkManager 对同一本书延迟合并保存，退出立即调度。前台启动和每小时调度负责补发、拉取。所有任务要求网络连接。账号授权失败需人工处理，网络失败进入 RETRY 并退避。缺少记录时视为待同步。

```text
DIRTY → EXPORTING → UPLOADING → SYNCED
   ↑          │            │
   └── 本地 rev 再次变化 ────┘
任何阶段 → RETRY → 再次调度
授权过期 → AUTH → 设置中重新授权
```

上传前后校验版本。上传成功只确认已导出的版本。对远端已有 PDF 使用相同 ID 更新与移动，首次上传通过 appProperties.paperId 查重。回传目录分页递归读取，按远端文件 ID 和版本去重，下载后解析到新的本地笔记并标记未读。未修改的回传本不会再次上传。用户主动编辑后可作为新的批注本上传。CloudDisk 是 WebDAV 和 OneDrive 的接入边界，提供目录、上传、列表和下载接口。

## 分阶段 MVP

| 阶段 | 当前交付 | 验收要点 |
| --- | --- | --- |
| Phase 1 本地手写 | 多级文件夹、回收站、笔盒、换纸、套索、橡皮、文字图片、自由插删复制排序和撤销 | 断网重开仍能编辑。换纸不改变笔迹。批量删页再撤销能恢复位置与内容 |
| Phase 2 文档与大屏 | PDF 目录和底图、图片、多格式幻灯片转换、独立分屏、双页批注、PDF 与长图导出 | 同本双开不同页。滚动、缩放和排序后笔迹对齐。核验复杂课件的还原效果及真机百页内存 |
| Phase 3 云端闭环 | Google 授权、版本跟踪、按目录上传、精排回传入口、重试与去重 | 配好实际签名和测试账号后，用真实 Drive 做首次、增量、离线恢复、撤销授权及外部回传验收 |

## 验证范围

[InkTest](../app/src/test/java/cn/paperink/note/InkTest.kt) 验证采样、几何、形状、双页边界、深层目录和旧版幻灯片记录。[AndroidTest](../app/src/test/java/cn/paperink/note/AndroidTest.kt) 在 Robolectric Android 14 与 15 原生图形模式下覆盖 Room、多页撤销、模拟手写、双开、长图像素、PDF 重读和版本竞争。Drive HTTP 测试使用本地模拟服务。真实设备的手写硬件、Google 登录、PdfRenderer 屏幕显示与系统省电调度仍需要实机验证。

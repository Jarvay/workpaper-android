# workpaper-android 优化评审记录

- 来源:合并千问与 hy4-flash 两份报告经核验属实的优化发现(含单方提出、经另一方确认的条目)。报告间异议的裁定历史已移除。
- 核验方式:关键论断逐条对照源码(P0 全部抽查、P1/P2 大部分抽查);机制性结论另对照 AndroidX / WorkManager / Android 14 / gradle-actions 官方资料。
- 日期:2026-12-30
- 状态说明:第一节所有条目均经源码核实属实;P0 全部 12 项已修复并通过编译与单元测试(单测仅模板用例,未覆盖 P0 逻辑);修复经二次源码核验后追加 4 处补丁(见 P0 表"二次补丁"标注),再次通过编译与单元测试;**2026-12-30 #4 的 `onCreate` 无条件 `startForeground` 经用户决策回滚(服从用户设置优先),恢复按 `enableNotification` 条件化调用,#4 其余修复保留**;**P1 全部 14 项已修复并经编译(`assembleDebug`/`testDebugUnitTest`)与 Rust 单测(`cargo test`)通过,修复方案见 P1 表"修复方案(已实施)"列;App 单测仍为模板用例,运行时行为待实机复验;**P2 于 2026-12-30 处理:#28(除 `Size.ORIGINAL`)、#29、#30、#32、#36 已修复并经 `assembleDebug`/`testDebugUnitTest` 通过;#27、#31、#33、#34、#35 经用户决策暂缓(详见 P2 表状态列);待验证与未定论事项集中在第二节。**2026-12-30 #13 图片下采样先经用户决策回滚(画质优先),随后以保画质版重实施(比率采样替代 2 的幂采样),见 P1 表 #13;P1 其余 13 项修复保留**

---

## 一、共识优化点(按优先级)

### P0 — 正确性 / 可靠性

| # | 问题 | 定位 | 修复(已实施) |
|---|------|------|------|
| 1 | 进程被杀后调度失忆:`currentRuleId`/`wallpapers` 仅内存态,进程重启后 `WallpaperWorker` 拿不到规则永久失败 | `Workpaper.kt:77,95`;`WallpaperWorker.kt:112-116` | 新增 `CURRENT_RULE_ID` 持久化;`applyRule`/`restoreCurrentRuleIfNeeded` 在 Worker、UnlockReceiver 重建规则与 `wallpapers`;`stop()` 原子清键。**二次补丁**:`restoreCurrentRuleIfNeeded` 恢复后等待派生流就绪(3s 超时兜底,消除 Worker 读到过期 null 的竞态);手动/小组件路径(`WallpaperReceiver`/`GenWallpaperReceiver`)同样先恢复;恢复后 `generateNextAlbumWallpaper` 按持久化 `LAST_INDEX` 续接序列 |
| 2 | 全视频相册 + 非动态壁纸模式死循环 | `Workpaper.kt:245-248` | 尝试次数上限 `wallpapers.size`,全为视频时返回 `null`。**二次补丁**:Worker 在结果为 null 且规则存在时重排定时闹钟,避免定时链首次触发后即停摆(覆盖全视频相册与瞬时生成失败两种情形) |
| 3 | `setNextWallpaper` 仅按 wallpaper 去重,手动换壁纸的 `isManual=true` 被吞掉 | `Workpaper.kt:209-211`;`WallpaperReceiver.kt:37` | 去重同时比较 `wallpaper` 与 `isManual` |
| 4 | `startService` 后台启动(O+ 抛异常)+ `startForeground` 仅在 `enableNotification=true` 时调用 + `mediaPlayback` 类型语义不符 | `Workpaper.kt:112`;`WorkpaperService.kt:45-57` | 改 `ContextCompat.startForegroundService`;Manifest 改 `specialUse` + subtype property;移除 `@Singleton`;`onStartCommand` 改返回 `START_NOT_STICKY`(原为 `super` 的隐式 `START_STICKY`)。**二次补丁**:`MainApplication` 自启加 try/catch 兜底,防 Android 12+ 后台拉起时 `ForegroundServiceStartNotAllowedException` 未捕获崩溃。**回滚(2026-12-30,用户决策:服从用户设置优先)**:`onCreate` 无条件 `startForeground` 恢复为按 `enableNotification` 条件化调用;由此产生的 FGS 超时崩溃已通过 `Workpaper.start()` 改为条件化启动修复,见下方注 |
| 5 | Alarm 精度与 Doze:`setRepeating(ELAPSED_REALTIME)` 不唤醒、无 `canScheduleExactAlarms()` 检查、`RTC` 而非 `RTC_WAKEUP` | `RuleReceiver.kt:86-94`;`NextRuleReceiver.kt:87-95` | 间隔改 `Long` 并校验;用 `ELAPSED_REALTIME_WAKEUP`/`RTC_WAKEUP` + `setExactAndAllowWhileIdle`(无权限降级 `setAndAllowWhileIdle`);Worker 执行后重排;去 `runBlocking` |
| 6 | 裸 `MainScope()` 不受生命周期管理(Receiver/Engine/ViewModel 普遍存在) | `LiveWallpaperService.kt:95,198,208`;`RuleReceiver.kt:61`;`WallpaperReceiver.kt:29`;`MainApplication.kt:50,68`;`AlbumDetailViewModel.kt:68,75,100,132,157` | 全项目清零 `MainScope()`:Receiver 用 `goAsync()` 封装的 `launchWithPendingResult`,Engine 合并订阅改用引擎自有 `engineScope`(`SupervisorJob()+Main.immediate`,`onDestroy` 取消),ViewModel 用 `viewModelScope` + `try/finally`,Compose 用 `rememberCoroutineScope()`,其余用显式可取消 scope |
| 7 | Worker 把主动跳过(听音乐/壁纸相同)当失败;且 `generateNextWallpaper()` 在 success 检查之前推进缓存(跳图);`lastWallpaperWorkerId` 内存字段跨进程去重失效 | `WallpaperWorker.kt:49-55,145-155`;`WallpaperReceiver.kt:40-54` | 跳过返回 `Result.success()`;缓存推进移至 success 之后;`beginUniqueWork(KEEP)` 替代内存去重;全工作体切 `Dispatchers.IO` |
| 8 | `UnlockReceiver` 静态 + 动态重复注册,解锁执行两遍,亮灭屏白唤醒 | `AndroidManifest.xml:102-110`;`MainApplication.kt:60-66`;`UnlockReceiver.kt:29` | 删除 `MainApplication` 动态注册与 Manifest 中 `SCREEN_OFF/ON`,仅保留静态 `USER_PRESENT` |
| 9 | `RuleForm` 无 Pexels Key 时下拉选项错位(过滤列表索引映射到全量枚举) | `RuleForm.kt:277-290` | 用同一份过滤后的 `availableApis` 驱动选项、选中索引与回调 |
| 10 | 默认样式优先级与 README 相反(`defaultStyle ?: ruleWithRelation.style`) | `Workpaper.kt:333` | 改 `ruleWithRelation.style ?: defaultStyle`;顺带修复 `RuleForm` 开关 `noStyle` 时误清 `styleId` |
| 11 | `StyleDao.exists` 查 `albums` 表;`findFlowById` 返回 `Flow<Style>?` 应为 `Flow<Style?>` | `StyleDao.kt:20,38` | `exists` 改查 `styles`;返回类型改 `Flow<Style?>` |
| 12 | `Migration_1_2`:游标未关闭、空列表生成 `VALUES ;` 致升级失败、URI 拼引号 | `Migrations.kt:18-34` | `cursor.use` + 事务包裹 + `ContentValues`/`db.insert` 替代拼 SQL + 空值与 JSON 异常保护 |

> 注:#4 原两参 `startForeground` 并不会抛 `MissingForegroundServiceTypeException`(官方文档确认调用未指定类型时回退使用清单声明值),修复改为显式 `ServiceCompat.startForeground` + `specialUse`,以解决条件性 `startForeground`、后台启动与类型语义;#7 `failure()` 为终态不重试,核心是跳图与去重失效,已改为 `Result.success()` 并延后缓存推进。
>
> 注(#4 回滚,2026-12-30):依"服从用户设置优先"决策,`WorkpaperService.onCreate` 不再无条件前台化,恢复条件逻辑——仅当 `enableNotification=true` 时调用 `startForeground`(异步协程等待 `settingsPreferencesFlow.first()`、`ongoing` 跟随 `notificationOngoing`、渠道创建以 Q+ 门控、两参调用,由清单 `specialUse` 提供类型回退)。曾与 `Workpaper.start()` 的无条件 `startForegroundService` 失配:`enableNotification=false` 时服务在超时窗口内未调用 `startForeground`,实机抛 `ForegroundServiceDidNotStartInTimeException`(已复现)。**修复**:`Workpaper.start()` 改为条件化启动——`enableNotification=true` 用 `startForegroundService`,否则用普通 `startService`,使启动方式与 `onCreate` 的条件化 `startForeground` 一致。残余取舍:关通知时服务为后台服务,受 O+ 后台运行限制;后台 `startService` 可能抛 `IllegalStateException`,由 `MainApplication` try/catch 兜底。
>
> 注(#6 回归与最终修复):Engine 订阅由 `MainScope` 改 `lifecycleScope` 后,实机出现"预览页正常、点【设置壁纸】→【主屏幕】黑屏";改回 `MainScope` 恢复正常,改用引擎自有 `engineScope` 仍复现黑屏(实机确认)。问题本质是时序而非作用域可否取消:预览→主屏会重新实例化引擎,主屏 Engine 错过 `imageUri`/`videoUri` 的首次发射,当前壁纸未被加载(settings 收集器恰好在 `init` 存活,故双击仍可切换),仅更换作用域无法稳定解决。**最终修复**:`onSurfaceCreated` 在 `initSurfaceView()` 后主动读取并应用当前值(`applyCurrentWallpaper`),用 `appliedImageUri`/`appliedVideoUri` 去重避免重复应用、`destroySurfaceView` 重置以便息屏复醒后重贴;并在 `WallpaperWorker` 设置图片/视频时清空另一类 URI,使二者互斥,避免引擎选错。编译通过;待实机复验主屏显示。

### P1 — 性能 / 内存 / 耗电 / 资源

| # | 问题 | 定位 | 修复方案(已实施) |
|---|------|------|------|
| 13 | 全尺寸图片解码无下采样:壁纸上限 1200×2400,1200 万像素原图约 48MB,单项收益最大的内存优化 | `Bitmap.kt:62-95`;`consts.kt:20-21` | **重实施(2026-12-30,保画质版)**:`bitmapFromContentUri` 重新引入 `maxWidth`/`maxHeight` 参数(默认 0=不采样);P+ 路径用 `applyExactSampleSize` 按目标像素尺寸做**比率采样**(`ceil(src/target)` 取大者,经反射调 `setSampleSize`,因本机 SDK 的 android.jar 无 `SampledDecoder`/`Decoder` 嵌套类),解码结果 ≥ 目标尺寸,再由 `scaleFixedRatio` 微缩放补齐——1200×2400 原图对 1080×2400 目标仅解到约 1080×2160(约 11% 放大),而非旧方案的 600×1200 砍半再放大;`fromStream` 兜底路径保留 2 的幂 `calculateInSampleSize`。调用方:`WallpaperWorker` 传 `wallpaperSize`、`NotificationHelper` 传 576、`ActionWidget` 传 256。编译与 `testDebugUnitTest` 通过;画质与内存收益待实机复验。原 2 的幂方案曾回滚(画质下降),本次为保画质重实施 |
| 14 | `handleBitmapStyle` 无条件整图 copy + Rust 侧每次操作 `pixels.clone()` 多次全图拷贝 | `Workpaper.kt:325`;`lib.rs:147,261,290` | `handleBitmapStyle` 仅当 bitmap 非 `ARGB_8888` 或不可变时才 copy;`lib.rs` 新增 `blur_in_place`/`noise_in_place`/`effect_in_place` 原地操作,消除 `pixels.clone()` 全图拷贝 |
| 15 | `coverBitmapFromContentUri` 未 `release()` `MediaMetadataRetriever` | `Bitmap.kt:56-60` | 改 `try`/`finally` 包裹并调用 `retriever.release()` |
| 16 | `blurHardwareBuffer` 不释放 `HardwareRenderer`/`RenderEffect`;且 `try` 始于 `acquireNextImage()` 之后,此前抛异常连 `imageReader` 也不关闭 | `Bitmap.kt:115-156` | 全函数包 `try`/`finally`,`finally` 释放 `hardwareBitmap`、清 RenderNode effect、按 API 调 `hardwareRenderer.destroy()`(U+),关 `image`/`imageReader`;`acquireNextImage` 之前的异常路径也能清理 |
| 17 | Rust blur 做 4 遍 box blur 且 f32 累加;`resize` 用 Lanczos3(Triangle 即可);`box_blur` 在 `width <= radius` 时越界 panic | `lib.rs:139-250,337,162-206` | blur 保留 2 轮 H+V(共 4 遍)整数 box blur 以逼近高斯(`u32` 累加替代 f32,`initial_radius` 钳制防越界);`resize` 改 `Triangle`;新增边界回归测试 `blur_radius_larger_than_dimensions_does_not_panic` |
| 18 | JNI 中转开销:每次调用经 `int[]`→`Vec<i32>`→`Vec<u8>` 双向全图拷贝,单张几十 MB 瞬时分配;建议 `AndroidBitmap_lockPixels` | `jni_interface.rs:28-114` | 引入 `AndroidBitmap_getInfo`/`AndroidBitmap_lockPixels`/`AndroidBitmap_unlockPixels` 直读直写像素(处理 ARGB_8888 字节序与 stride);非 ARGB_8888/硬件位图走 `getPixels`/`setPixels` 兜底,入口改调原地方法 |
| 19 | Room `allowMainThreadQueries()` 掩盖主线程查库 + 多处 `runBlocking` | `AppDatabase.kt:75`;`NextRuleReceiver.kt:46`;`NotificationHelper.kt:84`;`RetrofitClient.kt:60` | 去 `allowMainThreadQueries()`;非 Flow DAO 查询及对应 Repository/ViewModel 改 `suspend`,UI 校验改 `rememberCoroutineScope().launch`;`RuleFormViewModel`/`StyleFormViewModel` 改 `StateFlow` 加载;`NotificationHelper.titleAndText` 改 `suspend`;`RequestInterceptor` 用 Flow 收集缓存 `repoMirror` 去 `runBlocking` |
| 20 | 视频壁纸息屏/不可见仍 60fps 渲染(只 pause 播放器,不改 renderMode) | `WallpaperRenderer.kt:56-62` | `WallpaperRenderer` 新增 `setRenderingActive()`;视频壁纸在息屏或不可见时切 `RENDERMODE_WHEN_DIRTY`,可见且亮屏时恢复连续渲染;`onVideoVisibleChanged`/`changeVideoSource`/`screenStateReceiver` 联动 `isVisible`/`isScreenOn` |
| 21 | GL 资源释放线程归属:`renderer.destroy()` 在主线程调用、无 EGL 上下文,GL 删除实为空操作 → 纹理/program 泄漏;`GLWallpaperRenderer` 不校验编译/链接、不删 shader;`GLImageWallpaperRenderer.onDestroy` 不删 program | `LiveWallpaperService.kt:234,408-413`;`GLWallpaperRenderer.kt:11-26`;`GLImageWallpaperRenderer.kt:193-199` | `LiveWallpaperService` 新增 `destroyRendererOnGlThread()` 经 `queueEvent`+`CountDownLatch`(1s 超时)在 GL 线程释放 renderer;`GLWallpaperRenderer` 校验 shader 编译/program 链接并删 shader、提供 `deleteProgram()`;`GLImageWallpaperRenderer.onDestroy` 增删 program |
| 22 | 过渡时 `prevBitmap` 纹理重复上传 | `LiveWallpaperService.kt:328`;`GLImageWallpaperRenderer.kt:117-122` | 过渡时仅当 `currentBitmap == null` 才重传 `prevBitmap`(当前纹理已持有),避免整图再传 GPU |
| 23 | `GLImageWallpaperRenderer.onDrawFrame` 每帧 3 次 `glGetUniformLocation`,应缓存 location | `GLImageWallpaperRenderer.kt:92,100,103` | 于 `onSurfaceCreated` 缓存 `texture1`/`texture2`/`alpha` location,`onDrawFrame` 改用缓存字段 |
| 24 | `GLVideoWallpaperRenderer` 的 `updatedFrame`/`renderedFrame` 缺 `@Volatile`(跨线程读写) | `GLVideoWallpaperRenderer.kt:54-55` | 两字段加 `@Volatile` |
| 25 | `download.kt`:`body.bytes()` 全量入内存、`md5Hex` 受 Locale 影响、固定 5s 重试不区分 4xx、MediaStore pending 失败未清理 | `download.kt:54,131,165-167` | 8KB 缓冲流式写临时文件并增量计算 MD5(`toHex` 消除 Locale 影响);4xx 抛 `NonRetryableDownloadException` 不重试;MediaStore `IS_PENDING` 写/更新失败时 `delete` 清理;临时文件 `finally` 清理 |
| 26 | `AlbumDetailViewModel` 兜底路径每张图新建 `ImageLoader` 且不关闭结果 | `AlbumDetailViewModel.kt:313` | 复用单个 `ImageLoader`、禁 memory/disk 缓存,取宽高后 `recycle()` BitmapImage |

### P2 — 数据层 / UI / 工程化 / 安全

> 2026-12-30:P2 已处理 #28(除 `Size.ORIGINAL`)、#29、#30、#32、#36,经 `assembleDebug`/`testDebugUnitTest`/`lintRelease` 通过;#27、#31、#33、#34、#35 经用户决策暂缓,详见各行标注。新增 lint 门禁暴露的 2 个 error 已修复:`WorkpaperService.onStartCommand` 加 `@SuppressLint("MissingSuperCall")`(有意不调 super,返回 `START_NOT_STICKY`);`UpgradeDialog` 的 `actionApkDownloadId` 广播加 `setPackage`(配合 #29 的 `RECEIVER_NOT_EXPORTED`)。

| # | 问题 | 定位 | 状态(2026-12-30) |
|---|------|------|------|
| 27 | Room:`wallpapers` 缺索引(schema 10.json 唯一索引块属 `rule_album_relations`)、无外键级联、删除相册非事务 | `10.json:172-189`;`AlbumListViewModel.kt:45-67` | **暂缓(用户决策:迁移生成测试成本稍大)**。索引与外键级联属 schema 变更需升版本 10→11 并提供迁移(外键需重建表,SQLite 不能 ALTER 加外键,需先清理孤儿行);删除相册事务化为纯代码修复(`@Transaction`),不需升版本 |
| 28 | Compose:缩略图用 `Size.ORIGINAL` 解码;整 `Set<Long>` 传参致全网格重组;FAB `rememberInfiniteTransition` 非加载态常驻运行;`HomeScreen` 的 `Array` 不稳定参数 | `AlbumDetailScreen.kt:339-358,374-451,465-476,568-571`;`HomeScreen.kt:74` | **已修复(除 `Size.ORIGINAL`)**:`Size.ORIGINAL` 保留(用户决策:保持比例需要);选中状态改 `SnapshotStateMap<Long, Boolean>` 按键追踪,仅勾选项重组,`WallpaperItem` 改收 `checked: Boolean`;FAB 旋转动画仅在 `loading` 时创建;`HomeScreen`/`HomePagerScreen`/`TopBar` 的 `pages` 改 `List<WorkpaperPage>`(默认 `entries.toList()`) |
| 29 | `MainActivity`:重复观察同一 LiveData 且每次设置变更重调 `setContent`;内部广播注册为 `RECEIVER_EXPORTED` | `MainActivity.kt:67-82,88-90` | **已修复**:合并为单个观察者,`setContent` 仅在 `enableDynamicColor` 变化时重调(新增 `contentDynamicColor` 字段);两个下载广播接收器改 `RECEIVER_NOT_EXPORTED`(`ACTION_DOWNLOAD_COMPLETE` 可由任意应用发送,非系统专属,经核实) |
| 30 | `SettingsPreferences.equals` 仅比较 `hashCode()`;`runningPreferencesFlow` 缺 `distinctUntilChanged` | `SettingsPreferences.kt:30-32`;`utils.kt:128-143` | **已修复**:移除自定义 `equals`/`hashCode`,改用 data class 生成实现;`runningPreferencesFlow` 追加 `distinctUntilChanged()`(`RunningPreferences` 为 data class,equality 有效) |
| 31 | 安全:`usesCleartextTraffic="true"` 全局明文;ProGuard 未保护 `data.webWallpaperApi` 的 Gson 数据类;`PEXELS_API_KEY` 明文进 BuildConfig;APK 下载无签名/哈希校验 | `AndroidManifest.xml:47`;`proguard-rules.pro:27`;`app/build.gradle.kts:39` | **暂缓(用户决策:开源应用,暂时忽略)** |
| 32 | 依赖与构建:`junit.ktx` 为 `implementation` 而非 test;`ui-graphics` 重复声明;`fileTree("libs")` 目录不存在;`cargoNdkBuild` 只声明 outputs 未声明 Rust 源码输入;CI 用 JDK 17 而项目要求 JVM 21;`gradle-version: current` 应回归默认 `wrapper`;无 test/lint 门禁与 mapping 归档 | `app/build.gradle.kts:86,89,105,145`;`workpaper-lib/build.gradle.kts:40-57`;`release.yml:18,36` | **已修复**:`androidx.junit.ktx` 改 `androidTestImplementation`;移除重复 `compose.ui.graphics`(保留 BOM 管理项)与不存在的 `fileTree("libs")`;`cargoNdkBuild` 增加 `inputs`(src 目录、`Cargo.toml`、`Cargo.lock`);CI `java-version` 17→21;移除 `gradle-version: current`(回归 wrapper);CI 增加 `testDebugUnitTest lintRelease` 门禁;发布产物追加 mapping.txt 归档 |
| 33 | `gradle.properties` 未开 parallel/caching/configuration cache(开启前需验证兼容性,见二-B) | `gradle.properties` | **暂缓(用户决策:暂不处理)** |
| 34 | 测试仅两个模板用例,10 个 Room 版本无迁移测试 | `ExampleUnitTest`/`ExampleInstrumentedTest` | **暂缓(用户决策:暂不处理)** |
| 35 | 架构债:`Workpaper` 上帝类;全项目字段注入 `@Inject lateinit var` 不利测试;`WorkpaperService.onStartCommand` 与 `getRuleToApply` 重复 forced/prevRule 逻辑 | `Workpaper.kt`;`WorkpaperService.kt:64-91,291-312` | **暂缓(用户决策:暂不处理)** |
| 36 | 杂项清理:Service 级 `LifecycleRegistry` 只派发无人观察(与 Engine 级为两个独立 registry,`LiveWallpaperService.kt:58-59,64,74` 与 `:217,233`;补发 `ON_START/ON_STOP` 不改变现有行为,属清理项);`onImageVisibleChanged` 空实现;注释掉的 debug 日志;`JNIWrapper` 疑似未使用方法;后台 Receiver 中 Toast 应改通知;`getScreenSize()` 用 `Resources.getSystem()` 不准;Service 加 `@Singleton` 无效;`rule.interval*60*1000` 为 Int 乘法(溢出阈值约 35791 分钟,实际难触发) | `LiveWallpaperService.kt:260-262` 等 | **已清理(部分此前已随 P0/P1 完成)**:移除 `LiveWallpaperService` Service 级与 Engine 级两个只写 `LifecycleRegistry`(无人观察,连同 `LifecycleOwner` 实现与 import);移除空 `onImageVisibleChanged`,`onVisibilityChanged` 简化为仅视频分支;`JNIWrapper` 移除未使用的 `testConnection`/`passthrough`/`scaleFixedRatio`/`centerCrop`/`getInfo`/`setAlpha`(保留 `blur`/`noise`/`effect`;Rust 侧对应函数未动);`getScreenSize`/`getWallpaperSize` 改收 `Context` 并用 `context.resources.displayMetrics`(更新 `WallpaperWorker`/`Workpaper` 调用方)。**注**:`interval` Int 乘法已随 P0 #5 修复(`toLong()*60L*1000L`);`WorkpaperService` 的 `@Singleton` 已随 P0 #4 移除;注释 debug 日志与 Receiver Toast 经核查现状已无(Receiver 均已走通知),`showToast` 工具函数现无调用方,保留未删 |

---

## 二、待验证

### A. 需实机 / 实测验证

1. **前台服务实机行为**:修复后使用 `startForegroundService` + `specialUse`,需验证 Android 12+ 从后台广播拉起时的 `ForegroundServiceStartNotAllowedException` 限制,以及 `specialUse` 在各厂商 ROM 与 Play 政策下的表现。`MainApplication` 自启已加 try/catch 兜底(不崩溃,但被拒时调度仍会失败),实机验证仍需要。#4 回滚(2026-12-30)后 FGS 通知按 `enableNotification` 条件显示;曾与 `startForegroundService` 失配,实机复现 `ForegroundServiceDidNotStartInTimeException`,现已修复——`Workpaper.start()` 条件化启动(`enableNotification=true` 用 `startForegroundService`,否则用 `startService`),使启动方式与 `onCreate` 条件化 `startForeground` 一致。关通知时服务为后台服务,受 O+ 后台运行限制;后台 `startService` 可能抛 `IllegalStateException`(由 `MainApplication` try/catch 兜底)。
2. **GL 泄漏实际量级**:主线程 `glDelete` 无效(无当前 EGL 上下文、`preserveEGLContextOnPause=true`)机制成立;但 `GLWallpaperSurfaceView.detach()` 只调 `onDetachedFromWindow()`(`LiveWallpaperService.kt:500-502`),EGL 上下文实际何时销毁、泄漏是否累积到可见程度,需实机 dump 验证。
3. **量化估算未实测**:48MB 单图、JNI 几十 MB 瞬时分配、60fps 耗电幅度、blur 耗时均属理论推算;`box_blur` 的 `width <= radius` 越界逻辑确定,但未有复现用例。

### B. 方案取舍(未定论)

4. **rayon 并行(box blur)**:技术可行(水平按行、垂直按列并行,每块独立重算窗口和),但与 SO 瘦身目标冲突,且收益低于「合并 JNI 调用 + `AndroidBitmap_lockPixels`」;方案待定。
5. **configuration cache 兼容性**:项目有 `cargoNdkBuild` 自定义 `Exec` 任务与 AGP 9 + KSP,开启 `org.gradle.configuration-cache` 前需先验证兼容性。

### C. 需产品取舍

6. `enableOnBackInvokedCallback="false"`(预测式返回可能与壁纸预览冲突);`allowBackup="true"` 但备份规则为空模板(跨设备恢复后 URI 授权不存在);ExoPlayer 迁移;`Workpaper` 拆分与构造器注入;ABI 裁剪(x86_64 仅模拟器需要);`isMusicActive` → AudioFocus。

---

## 三、动手顺序

1. **功能与耗电**:`MainScope` 泄漏修复 + Worker 跳过语义/`beginUniqueWork` 去重 + 图片按目标尺寸比率采样解码(#13 保画质重实施)
2. **后台可靠性**:进程死亡状态持久化、`UnlockReceiver` 去重、前台服务启动方式与类型、死循环与 `isManual` 修复
3. **渲染层**:Engine 取消 `MainScope` 泄漏并清理生命周期事件(Service 级 registry 冗余;补发 `ON_START/ON_STOP` 属清理项)、GL 资源经 `queueEvent` 在 GL 线程释放、视频息屏切 `RENDERMODE_WHEN_DIRTY`、缓存 uniform location
4. **数据与 UI 正确性**:去 `allowMainThreadQueries()`、补索引/级联/事务、修 `Migration_1_2`、`StyleDao.exists`、`RuleForm` 选项错位、默认样式优先级
5. **性能**:合并 JNI 调用 + `AndroidBitmap_lockPixels`、`handleBitmapStyle` 跳过无谓 copy、评估 ExoPlayer 迁移
6. **工程化**:~~安全(明文流量、导出广播、ProGuard、API Key)~~(#31 暂缓)、CI 统一 JDK 21 + wrapper + 测试/lint 门禁、依赖清理(#32 已完成,2026-12-30)、补 Room 迁移与核心逻辑单测(#27/#34 暂缓)

> 动手顺序中涉及待验证项(配置缓存兼容性、前台服务 ROM 行为、GL 泄漏量级)时,先按第二节确认后再实施。
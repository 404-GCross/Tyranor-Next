# SystemNNN 单库运行库接入实施记录

- 日期：2026-12-21
- 方案：单库发行与 TYN 独立拉取（方案 A，独立复制 Fetch 任务）
- Emberfall 发行基线：`native-arm64-810a494-3`（完整提交 `810a494b52de5034072fa41afcb49d3c56300a06`）
- 状态：P4–P6 完成；P7 待实施

上游 Emberfall 的实施与证据见其仓库 `docs/native-runtime-release.md`。本记录按阶段追加 TYN 侧的提交、验证命令、结果与未验证项。

## P4 · TYN 独立 Fetch 任务

- 新增 `gradle/systemnnn.properties`：仅两个键，LF 行尾：
  - `release=native-arm64-810a494-3`
  - `libsystemnnn.so=213c610f5bd0036b8f048801afcb5bd92377bd12b566106e1816b8272ce6cec0`
- 新增 `buildSrc/src/main/java/buildlogic/FetchSystemNnnRuntime.java`：从 `FetchKrkrsdl3Runtime.java` 独立复制，使用 Emberfall Release 仓库与 `libsystemnnn.so`；保留 lockFile/offline/jniDirectory，严格校验键集合与格式；移除 SDL3/graphics_bridge 及扫描清理 `*.tmp` 的 krkr 专用逻辑，不触碰其他引擎目录，仅清理本次唯一临时文件；连接/读取超时 30s/90s；失败信息包含 URL、目标路径与原因。
- 根 `build.gradle.kts` 独立注册 `fetchSystemNnnRuntime`（输出 `build/systemnnn-runtime`，`outputs.upToDateWhen { false }`）；原 `fetchKrkrsdl3Runtime` 未改动。

### 验收结果（TYN 工作区，HEAD 813d296e + P4 改动）

| 场景 | 命令 | 结果 |
| --- | --- | --- |
| 首次在线拉取 | `./gradlew fetchSystemNnnRuntime --info --no-daemon` | 成功，从 Release 下载 5,999,608 B 到 `build/systemnnn-runtime/arm64-v8a/libsystemnnn.so`，SHA-256 `213c610f…2ce6cec0` 与锁一致 |
| 离线复用 | `./gradlew fetchSystemNnnRuntime --offline --info --no-daemon` | 成功，`Reusing verified …`，无网络请求 |
| 离线缺失 | 移走库后执行 `--offline` | 退出 1；错误含目标路径、release、URL 与去掉 `--offline` 的提示 |
| 损坏重拉 | 覆写库后在线执行 | 成功重新下载并校验，摘要恢复一致，目录无 `.tmp` 残留 |
| 摘要不符 | 临时把锁摘要改为全零并删除库后在线执行 | 退出 1；`SHA-256 mismatch` 含 URL/目标/expected/got；目标文件未创建，无 `.tmp`；锁与库已恢复 |
| 网络失败 | 临时使用格式合法但不存在的 Tag，删除库后在线执行 | 退出 1；`Cannot fetch <URL> to <target>: <reason>`；目标未创建，无 `.tmp`；已恢复锁并重新拉取 |
| 额外键 | 临时追加 `extra=bad` | 退出 1；`Expected a native systemnnn release and one SHA-256 pin` |
| 目录隔离 | 检查构建目录 | 仅生成 `build/systemnnn-runtime/arm64-v8a/libsystemnnn.so`；未改动 `build/krkrsdl3-runtime` 或原 Fetch 类 |

未验证项：打包输入与来源校验（P5）、运行时摘要缓存/回退（P6）、旧库移除与设备回归（P7）。

## P5 · 打包输入与来源校验切换

- `app/build.gradle.kts`：`engineRuntimePackDirectories` 增加独立分支
  `"systemnnn" -> rootProject.tasks.named<buildlogic.FetchSystemNnnRuntime>("fetchSystemNnnRuntime").flatMap { it.jniDirectory.dir("arm64-v8a") }`，保留原 `bundledEngineRuntimePacks`、压缩与 APK 排除规则。
- `tools/check-systemnnn-runtime.py` 重写：
  - 严格读取 `gradle/systemnnn.properties`（仅 `release`/`libsystemnnn.so` 两键，拒绝额外/缺失/重复/非法格式）；
  - 解析 `ffmpeg-source.txt`：必须为 `SIRENA-Core/SystemNNN-Emberfall/tree/<40位提交>`，拒绝 PorisRora 来源；`Emberfall release` 与锁一致且 7 位短提交等于来源 commit 前 7 位；记录的大小和摘要与锁、实际文件一致；
  - 库路径固定 `build/systemnnn-runtime/arm64-v8a/libsystemnnn.so`，缺文件提示运行 `fetchSystemNnnRuntime`，不再读取或回退旧 `jniLibs`；
  - 保留 ELF64/小端/AArch64/ET_DYN 检查、186 个 JNI 导出符号检查（`--nm` 可覆盖）、APK 单一 `assets/engine-runtime/systemnnn.zip.xz` 且内层仅 `libsystemnnn.so` 与库字节一致的检查。
- 许可/来源记录：`ffmpeg-source.txt` 更新为 Release `native-arm64-810a494-3`、完整提交 `810a494b52de5034072fa41afcb49d3c56300a06`、5,999,608 B、SHA-256 `213c610f…2ce6cec0`；`upstream-source.txt` 改为 SIRENA-Core 固定链接（保留 tinyan 参考与 PorisRora 署名）；`ffmpeg-build.sh` 与 Emberfall 构建脚本字节一致（SHA-256 `9a91cf35…`）。历史 PorisRora 记录仅留在 Git 历史用于旧版本回退。
- CI/发版：`android-ci.yml` 的 `regression-checks` 在检查脚本前同 job 执行 `./gradlew fetchSystemNnnRuntime --no-daemon`；`assemble-debug` 对 Debug 与 Release/R8 的每个 APK 循环执行 `check-systemnnn-runtime.py --apk`（无 APK 即失败）；`android-beta-release.yml` 对每个 release APK 增加同类循环；krkrsdl3 检查未改。

### 验收结果（HEAD 0b08682b + P5 改动）

| 场景 | 结果 |
| --- | --- |
| 来源校验 | `python3 tools/check-systemnnn-runtime.py` PASS：Emberfall `810a494…`、release `native-arm64-810a494-3`、5,999,608 B、摘要一致、186 JNI exports |
| 负向校验 | 缺库（提示 fetch、无旧 jniLibs 回退）、PorisRora 来源、Tag 短提交不符、大小不符、旧 APK 混入旧库均退出 1；恢复后 PASS |
| 直接打包依赖 | `:app:packageSystemnnnRuntimePack --dry-run` 依次含 `:fetchSystemNnnRuntime` → `verifySystemnnnRuntimePackSources` → `packageSystemnnnRuntimePack`；删除本地缓存库后实际执行该任务自动重新拉取，容器 `systemnnn.zip` 仅含 `libsystemnnn.so` 且 SHA-256 等于锁摘要 |
| Debug APK | `:app:assembleDebug` 成功（146,704,338 B）；`--apk` 校验 PASS；APK 无 `lib/*/libsystemnnn.so` 副本、恰有一个运行库分包且解压后摘要与锁一致 |
| Release/R8 APK | `:app:assembleRelease` 成功（116,164,696 B）；`--apk` 校验 PASS；R8 后 DEX 保留 `NativeGame`、`NativeUiPreview`、`MoviePlayback`、`SystemNnnHost`、`PlayerActivity`、`GameResourcePaths.encodeFilename`（`consumer-rules.pro` 保留 `com.tyranor.runtime.systemnnn.**`） |
| krkrsdl3 回归 | `check-krkrsdl3-runtime.py` 对 Debug/Release APK 均 PASS（`native-arm64-8bd2597-6`） |
| 宿主契约与单测 | `./gradlew :app:verifyEngineIntegration testDebugUnitTest --no-daemon` 成功 |
| 无旧库临时检出 | 在 `fd7e6825` 的临时 worktree 删除 `engine/src/main/jniLibs/arm64-v8a/libsystemnnn.so` 后执行 `:app:packageSystemnnnRuntimePack` 成功；自动拉取并打包 5,999,608 B / `213c610f…` 单库 |

未验证项：运行时摘要缓存/回退（P6）、旧库移除与真机全链路回归（P7）。

## P6 · TYN 运行时缓存与回退

- `engine/build.gradle`：通过 `providers.fileContents` 读取 `gradle/systemnnn.properties`，严格校验 `release`/`libsystemnnn.so` 两键与格式（非法抛 `Invalid systemnnn runtime pin`），注入 `BuildConfig.SYSTEMNNN_RUNTIME_SHA256`；保留 `KRKR_RUNTIME_SHA256` 逻辑。
- `NativeRuntimePack.kt`：`PACK_SYSTEMNNN` 分支增加精确库名 `libsystemnnn.so`、预备阶段（`ensure`）已解压缓存摘要校验、不匹配时自动从 APK 重解压；`install` 在写 stamp/替换 root 前校验 staging 摘要，失败抛 `Invalid systemnnn runtime digest` 且不替换活动目录；`expectedStamp` 返回 `"$stamp:${BuildConfig.SYSTEMNNN_RUNTIME_SHA256}"`；`libraryPath` 仍仅检查 stamp 与精确文件名，不在 Activity UI 线程计算摘要；krkrsdl3 分支行为保持不变。
- 调用路径核对：启动链经 `EngineLauncher.launch` 的 `withLaunchDiagnostics`（`Dispatchers.IO`）→ `BuiltinLaunchCoordinator` → `ensure`；存档 ZIP 导入在 `GameSaveManager.importFromZip` 的 `Dispatchers.IO` 调 `ensure`；单游戏布局配置在 `Dispatchers.IO` 调 `ensure`；`PlayerActivity`/校验服务经 `libraryPath` 加载，不算摘要。

### 验收结果（真机 MAA-AN10 / Android 17，安装 P6 Debug APK）

| 场景 | 结果 |
| --- | --- |
| 锁注入与配置缓存 | 生成的 `BuildConfig.SYSTEMNNN_RUNTIME_SHA256` 为 `213c610f…`；临时改锁为其他合法摘要后 `generateDebugBuildConfig` 重算并更新字段，恢复锁后日志显示 `configuration cache cannot be reused because file 'gradle/systemnnn.properties' has changed` 并恢复原值；非法锁触发 `Invalid systemnnn runtime pin` 失败 |
| 覆盖升级首启 | `adb install -r` 保留应用数据（游戏库数据库仍在）；旧缓存 stamp `1797772205959:1.85`（无摘要）与新 APK 不匹配，首次启动自动重解压 `libsystemnnn.so` 为 `213c610f…`，stamp 更新为 `1797785527019:1.85:213c610f…`；启动遮罩→开场，`:systemnnn` 进程存活 |
| 重复启动 | 再次启动后库 mtime/inode 与 stamp 均未变化（直接复用缓存），进程存活 |
| 缓存损坏 | 覆写解压库为 `a7f0f1…` 后启动，`ensure` 检测摘要不符并从 APK 重解压恢复 `213c610f…`（inode 更新），游戏正常启动；无 `Invalid systemnnn runtime digest`/崩溃日志 |
| 离线首次启动 | 删除 `files/engine_runtime/systemnnn` 并在飞行模式（`airplane_mode_on=1`）下启动，成功从 APK 解压 `213c610f…` 并写入含摘要 stamp，游戏进程存活；随后关闭飞行模式 |
| 同版本换库（旧摘要） | 临时 worktree 以 `ecc4a118` 构建同 versionCode/versionName APK（锁摘要改为旧库 `e57f881…`、分包为旧 0.8.1 单库）：覆盖安装后首次启动重解压为 `e57f881…`，stamp `1797786075033:1.85:e57f881…`，`:systemnnn` 进程存活 |
| 同版本回退恢复 | 重新安装锁定 `213c610f…` 的同版本 APK 后启动，再次重解压为 `213c610f…`，stamp `1797786107888:1.85:213c610f…`，进程存活；`sav` 与 cfg 哈希不变 |
| 解压暂存校验失败 | 临时 worktree 构建“BuildConfig 摘要为新库 `213c610f…`、分包为旧库 `e57f881…`”的 APK；删除缓存后启动：日志 `NativeRuntimePack: prepare systemnnn runtime pack failed` / `java.io.IOException: Invalid systemnnn runtime digest`；`files/engine_runtime/systemnnn` 保持不存在且无 staging 残留；界面显示「启动失败：引擎运行库未就绪，请重启应用或检查安装包完整性」；krkrsdl3 缓存与 stamp 未变化；恢复正式 APK 后启动重新解压 `213c610f…` 并正常运行 |
| 存档保护 | 上述场景前后 `sav/*` 与 `init/emberfall-system.cfg` 的 SHA-256 与 P0 基线一致 |

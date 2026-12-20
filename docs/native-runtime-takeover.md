# SystemNNN 单库运行库接入实施记录

- 日期：2026-12-21
- 方案：单库发行与 TYN 独立拉取（方案 A，独立复制 Fetch 任务）
- Emberfall 发行基线：`native-arm64-810a494-3`（完整提交 `810a494b52de5034072fa41afcb49d3c56300a06`）
- 状态：P4 完成；P5–P7 待实施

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

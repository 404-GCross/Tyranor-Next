# LiveMaker 宿主启动协议

主 App（Tyranor Next）与 LiveMaker 外置宿主（[SIRENA-Core/Tyranor-Next-Livemaker3](https://github.com/SIRENA-Core/Tyranor-Next-Livemaker3) / `com.tyranor.next.livemaker`）之间的启动约定，协议版本 `1`，参照 [Minori 宿主启动协议](Minori宿主启动协议.md) 设计。主 App 侧实现见 [LiveMakerExternalEngineModule](../app/src/main/java/com/tyranor/next/core/engine/external/LiveMakerExternalEngineModule.kt) 与 [LiveMakerSettings](../app/src/main/java/com/tyranor/next/core/settings/LiveMakerSettings.kt)。

主 App 不维护作品清单，不要求用户手动重命名或放置 `livemaker.runtime` 标记文件；按 VF 封包结构通用识别 LiveMaker 目录后交由宿主解析并运行。

## 1. 组件

| 项目 | 值 |
| --- | --- |
| 包名 | `com.tyranor.next.livemaker` |
| Activity | `com.tyranor.next.livemaker.LiveMakerLaunchActivity`（exported） |
| Action | `com.tyranor.next.livemaker.action.RUN` |
| `versionCode` | 主 App 最低要求 `1` |
| Release | 标签 `v<版本>`，资产名固定 `Tyranor-Next-LiveMaker.apk` |

主 App 使用显式组件启动，不回退到隐式 Intent。宿主自行申请读取游戏目录所需的“所有文件访问权限”。

## 2. Intent extras

前缀统一为 `com.tyranor.next.extra.`。

| 名称 | 类型 | 必带 | 语义 |
| --- | --- | --- | --- |
| `PROTOCOL_VERSION` | int | 是 | 当前为 `1` |
| `ENGINE` | String | 是 | 固定 `livemaker` |
| `GAME_ID` | String | 是 | 主 App 游戏库条目标识，仅用于日志与诊断，**不得**用来区分存档 |
| `GAME_NAME` | String | 是 | 游戏库显示名，最长 200 字符，可能为空串，仅用于展示 |
| `GAME_DIR` | String | 是 | 游戏目录规范化绝对路径 |
| `SETTINGS_JSON` | String | 是 | 见第 3 节 |
| `LOCALE` | String | 是 | 主 App 界面语言的 BCP 47 标签，用于宿主提示与菜单文案 |

主 App 不发送 `GAME_KEY` 或入口脚本路径；宿主从游戏目录自动发现封包（`game.dat`、`<name>.ext`+`<name>.dat`、其余含 `live.lpb` 的 `.dat`、尾部附加 VF 的 `.exe` 或根目录散文件 `live.lpb`），并按 `hex(SHA-256("livemaker\0" + canonicalPath)[0..12])` 派生私有存档目录 `filesDir/games/<GAME_KEY>/userdata/`。

## 3. `SETTINGS_JSON`

一个 JSON 对象。**字段缺省表示「跟随引擎默认」**；只有用户在主 App 中显式配置过的字段才会下发。

| 字段 | 类型 | 取值 | 主 App 默认 | 宿主应用方式 |
| --- | --- | --- | --- | --- |
| `textSpeed` | int | 0..100，越大越快（100 = 立即显示） | 不下发 | 缩放对白逐字打字机速度 |
| `bgmVolume` | int | 0..100 | 不下发 | 循环 BGM 通道主音量倍率 |
| `seVolume` | int | 0..100 | 不下发 | 单次 SE / 语音通道主音量倍率 |
| `screenEffects` | boolean | | 不下发 | 粒子 / 火焰 / 波纹 / 转场效果开关 |
| `menuButton` | boolean | | 不下发 | 右上角悬浮菜单按钮显示开关 |

## 4. 容错与目录规则

- 未知字段与未知 extra 忽略；已知整数字段超出 0..100 夹到范围内；类型错误忽略并记日志；非法或缺失 `SETTINGS_JSON` 按空对象处理。
- 收到高于 `1` 的 `PROTOCOL_VERSION` 时，宿主提示用户更新宿主，不猜测执行。
- 游戏目录严格只读，必须位于可共享存储且不得位于 `Android/data` 或 `Android/obb` 下；存档与缩略图保存在宿主私有目录，主 App 不直接读写。

# 更新记录（Changelog）

> 分支：`Testing`　日期：2026-12-04

## 2026-12-04 移除普通版 gForceMax，接入 gForceMax-E（科研版）

### 移除普通版 gForceMax

- 通用 SDK 不再支持普通版 gForceMax：删除 `Test Cases/Automation/device_specs/gForceMax.json`，并从 `config/config.json` 的 `devices` 中移除普通版登记（9AA7 / 9AA0）。
- `core/AppConfig.kt` 内置默认设备清单同步移除普通版 gForceMax 条目。
- 手工用例目录 `Test Cases/Manual Cases/gForceMax/` 改名为 `gForceMax-E/`，用例内容同步更新。

### 新增 gForceMax-E（科研版）

- 新登记科研版 gForceMax-E：identity `9A9B`、MAC `BC:93:2A:3F:9A:9B`，`targetIdentity` 默认 `9A9B`。
- 新增 `device_specs/gForceMax-E.json`：8 通道 EMG、GEST（约 15.625Hz）、13 通道 IMU 聚合、8 通道 IMPEDANCE；EMG 500/1000Hz、IMU 50/100/200Hz。
- 已知固件现象：设备 `DeviceInfo.modelName` 可能上报 `gForceUltra`，以 `config.json` 登记为准，不据此切换 spec、不判 FAIL。

### 配置与工具链

- `config/config.json` 当前登记 3 台：Cerelax-Pro（9746）、OB6000C（6C6B）、gForceMax-E（9A9B，科研版）。
- `ProbeDeviceTest` 支持按已登记 model/identity 优先命名 spec；IMPEDANCE 的 `coStream` 按设备是否存在 EEG 推断。
- `probeDevice` Gradle 任务改为 `adb install -r -t` + `am instrument`，先清远端 probes 再 pull，避免 `connectedDebugAndroidTest` 卸载清空；`syncAutomationAssets` 由 Copy 改为 Sync，清理残留 spec。
- 清理代码中普通版 gForceMax 的历史注释；`AppConfig.DEFAULT` 与 `known_issues.json` 键同步为 gForceMax-E（9A9B）。

## 2026-12-01 SDK 1.5.0 升级与算法模块移除

### SDK 升级

- `app/libs/sensorcapi-release.aar`：**1.4.6 → 1.5.0**（取 `origin/master`）。
- `getVersion()` 实测 `1.5.0+g14693da5`。
- 主链路 API（扫描/连接/起停流/参数/bin 录制回放）无破坏性变更。
- ABI 收窄为 `arm64-v8a` / `x86` / `x86_64`（移除 `armeabi-v7a`）；项目现有 `abiFilters` 不受影响。

### 移除算法模块（公共 SDK 不再支持 SensorAlgo）

- 1.4.6 的 `SensorAlgo` 属误发布（仅 RONGTAI 定制），1.5.0 公共 SDK 不提供，本次移除属纠错，不是功能回退。
- 删除 Demo 侧 **22 条算法用例**：`DATA-FUNC`、`DATA-PERF`、`DATA-ROB`、`PARAM-FUNC`、`PARAM-BND`、`ASYNC-FUNC`、`MISC-FUNC`、`MISC-BND`、`BIN-ROB` 中的算法条目。
- 删除算法专属辅助：`SensorAlgo` 扩展、`collectAlgoBatches`、`algoRows/algoHeader/algoField/algoStep`；保留被非算法用例复用的 `algoError`、`safeSetParam`、`safeGetParam`。
- 删除 `DeviceSpec.relax` 字段、`Cerelax-Pro.json` 的 `"relax": true`，并同步移除 `USAGE.md` 中的放松指数说明。

### 手工用例清理与编号重排

- 删除三型号算法章节共 **55 段**（Cerelax Pro / OB6000C 各 22、gForceMax-E 12）。
- `DEV-SM-020`、`LOG-FUNC-006` 原文档写的是算法内容，与自动化编号不一致，已改写为与自动化一致的非算法用例（`isAutoReconnecting`、`DATA_LOG_ENABLED`）。
- 删除后编号前移，保证不断号：
  - `DATA-FUNC`：018→017、023→018
  - `MISC-BND`：004→001、005→002、006→003
  - `MISC-FUNC`：012→011、013→012
- 非算法导致的既有空号（`BIN-BND-003`、`BIN-FUNC-011`、`DATA-BND-003/006`、`MULTI-BND-002`）保持不变。

### 1.5.0 新增接口覆盖

- 新增 `MISC-FUNC-005`（Demo + Instrumentation）：`SensorBleBridge.loadSensorLibrary()` 重复调用幂等、`BuildConfig` 常量、`SensorProfile` 非 `final`、SDK 版本基线。
- `CTRL-FUNC-014` 由「`getCapiVersion() > 0`」升级为「`== 26` 且 `getVersion()` 以 `1.5.0` 开头」；E2E Smoke 增加版本前缀断言。
- 版本基线集中到 `TestConfig.EXPECTED_SDK_VERSION_PREFIX` / `EXPECTED_CAPI_VERSION`，升级 AAR 时只改一处。
- 三型号 10 章补入 `MISC-FUNC-005` 手工条目，恢复脚本与文档一一对应。

### 规模现状

- Demo 自动化 **167 条**；Instrumentation **145 个**章节用例方法（Demo 子集，差 22 条已知未实现项）。
- 手工用例：Cerelax Pro **173 条**、gForceMax-E **166 条**、OB6000C **166 条**。
- 除 `HW-MAN-*` 人工硬件项外，Demo 与 Cerelax 手工用例已一一对应。
- 静态分析详见 [1.4.6_to_1.5.0_impact_analysis.md](Test%20Cases/VersionChangeImpact/1.4.6_to_1.5.0_impact_analysis.md)。

## 2026-11-25 手工用例同步

- **Cerelax Pro**：手工用例 176 → 194。新增 `CTRL-FUNC-014/015/016`、`BATT-FUNC-005/006`、`MISC-BND-004~006`、`MISC-FUNC-012`、`SYS-ROB-001~009`。
- **gForceMax-E**：手工用例 122 → 177。按 spec 补 55 条；未写入 16 条不适用用例（EEG/PPG/SPO2 等）。
- **OB6000C**：手工用例 119 → 186。按 spec 补 67 条（含 EEG 真实性、算法、性能）；未写入 5 条不适用用例（PPG/SPO2 等）。
- **08 章**：三个型号统一新增系统级异常场景 `SYS-ROB-001~009`（7 条 semi-auto + 2 条 manual）。
- 自动化规模现状：Demo 188 条；Instrumentation 144 个方法（22 个 `@Ignore`），仍为子集。
- 手工用例与自动化 ID 已按 spec 对齐；剩余差异仅为 `HW-MAN-*` 人工硬件项及 spec 不适用项。

## 2026-11-24 概览

本次更新以「**Android 自动化测试对齐 Python 仓库的 spec 驱动范式**」为主线，把原先散落在
`app/src/androidTest/` 里的型号耦合用例，重构为「通用用例 + 外部配置/规格」的架构，并补齐了
设备能力探测、Demo 侧自动化执行器与多设备接入能力。同时把 SDK AAR 升级到 1.4.6。

核心变化一句话：**换设备 = 改 `config.json` 的 `targetIdentity` + 换对应 `device_specs/<model>.json`，
不用重编 APK、不用改用例代码。**

---

## 1. SDK 升级

- `app/libs/sensorcapi-release.aar`：**1.3.8 → 1.4.6**
- 手工用例（Cerelax Pro 01~10 章）随 1.4.6 语义同步更新。

## 2. 测试架构重构（spec 驱动）

- 测试从 `app/src/androidTest/java/com/oymotion/sensorcapiktdemo/`（平铺、型号耦合）迁移到
  `Test Cases/Automation/`，目录结构与 Python 仓库 `Test Cases/Automation/` 对齐：

  | 位置 | 用途 |
  |---|---|
  | `Test Cases/Automation/config/config.json` | 目标设备 + 通用参数（单一事实来源） |
  | `Test Cases/Automation/device_specs/<model>.json` | 各型号能力规格（唯一型号差异来源） |
  | `Test Cases/Automation/core/` | 配置/spec/公共辅助（main 与 androidTest 共用） |
  | `Test Cases/Automation/Generalized/00~10` | 章节目录用例（与手工用例章节一一对应） |
  | `Test Cases/Automation/probes/` | 设备能力探测探针 |

- 新增 spec 驱动核心类：`AppConfig` / `TestConfig` / `DeviceSpec` / `SpecStore` /
  `CerelaxSpec` / `CerelaxTestSupport`。
- 配置/规格加载优先级：**设备端外部 JSON > APK assets > Kotlin 内置默认**，任一层失败只记日志并回退。

## 3. 设备能力探针

- 新增探针：`probes/ProbeDeviceTest.kt`（能力探测）、`FilterProbeTest.kt`（滤波读写诊断）。
- `app/build.gradle` 新增 `probeDevice` Gradle 任务，实现「探测 → adb pull 结果 →
  生成 `device_specs/<model>.json` → 幂等更新 `config.json` → push 回设备」的闭环：

  ```powershell
  .\gradlew.bat probeDevice -PprobeIdentity=9746
  ```

## 4. Demo 侧自动化

- 新增 `AndroidAutomationTests/`（`runner` / `context` / `report` / `types` / `cases/01~10`），
  作为 Demo App「自动化」Tab 的执行器。
- 新增 `app/src/main/.../AutomationScreen.kt`，提供 Demo 内运行时切换目标设备、跑用例、
  生成 JSON + TXT 双格式报告的能力。

## 5. 设备接入与手工用例

- 登记当前在用设备，并补齐对应 `device_specs`：

  | 型号 | identity | MAC |
  |---|---|---|
  | Cerelax-Pro | 9746 | BC:93:2A:3F:97:46 |
  | OB6000C | 6C6B | 78:1C:9D:E4:6C:6B |
  | gForceMax-E | 9A9B | BC:93:2A:3F:9A:9B |

- 新增手工用例目录：`Test Cases/Manual Cases/gForceMax-E/`、`Test Cases/Manual Cases/OB6000C/`。

## 6. 构建配置

- `app/build.gradle` 新增 sourceSets 划分（`main` 与 `androidTest` srcDirs 互不重叠）、
  `syncAutomationAssets`（把 config/spec JSON 打进 assets 兜底）、`probeDevice` 任务。

---

详细使用说明见 [Test Cases/Automation/README.md](Test%20Cases/Automation/README.md) 与
[Test Cases/Automation/USAGE.md](Test%20Cases/Automation/USAGE.md)。

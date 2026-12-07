# 功能运行状态与主动观测

首页运行状态卡片可进入功能运行状态页面。页面使用现有 Compose Material 3 主题、圆角卡片和横向筛选标签（全部/异常/已启用），对应首页的 11 个业务功能。每个功能分别显示 Hook 安装状态和 selfcheck 配置比对状态，点击卡片展开进程、层、组件、快照时间/PID、异常以及未通过项的预期值/观测值。

## 职责边界

- Hook 安装器只记录安装时的计数和结果；业务回调不依赖诊断页面，也不执行观测或数据比对。
- native 延用现有 schema 1 状态文档、spool 和 root relay，在客户端自己的设备保护目录 `files/<SUBMODULE_CONFIG_DIR>/status/` 落地文件。客户端直接读取自己的目录，不为诊断调用 root。
- Xposed 延用 `IArirangService.reportRuntimeStatus`，只用宿主已有的 Binder 连接。安装后异步上报，连接建立/重连时补发。native/Xposed 待写入队列按 `(layer, producer)` 区分。
- `diagnostics-contract` 是两个 APK 编译时共用的协议源文件，仅定义观测数据和编解码，不依赖配置、业务 Hook 或 root。
- selfcheck 只运行普通应用权限允许的 API，返回各通道的观测数据，不读取 Arirang 配置，不通过特权 IPC 请求配置，也不做配置比对。传感器返回按类型区分的原始样本。
- Arirang 的 `data/diagnostics` 负责读取状态文件、构造配置预期和比对。页面只渲染结果。

## submodule 安装证据与文件交付

native 使用独立的 `status/install_status` 计数策略区分未启用、完全失败、部分成功、完整安装与已知覆盖缺口。设备字段、设备/标识符/SIM 的属性读取、传感器列表和事件精度分别上报。属性层把外部 `getprop` 覆盖作为第六项安装能力，要求 `execve`、`__system_property_foreach` 和属性读取回调同时安装；缺少该能力时，即使其他进程内读取器全部安装，也报告降级。安装计数本身不证明每次调用的返回值正确；DRM 延用 vtable 成功、inline 降级和未安装失败的上报。

传感器/属性安装器保留上次实际结果，重复安装返回缓存证据，避免把已经安装的 Hook 误报成失败。`system_server` 的 native 传感器/属性/Build 字段 Hook 由 `libarirang_system_hook.so` 统一安装并发布状态文档（`ArirangZygisk` 仅负责可选的按应用时区 CoW，不再在 `preServerSpecialize`/`postServerSpecialize` 安装或上报）。配置快照在状态上报中保留，不从已被 move 的配置对象读取。

shell 按设备、标识符、SIM 的 resetprop 阶段分别记录成功/尝试计数；全失败和部分失败单独处理。shell 文档携带配置文档版本和分区版本，boot_id 不可读时使用时钟推导的启动 ID。

root 创建客户端状态目录后设置 app UID/GID 和 0755，避免 umask 077 留下 root 0700 目录。spool 的 SELinux 规则补齐临时文件原子发布需要的 rename/unlink/setattr 和目录 remove_name。没有为 `system_server`/`radio` 开放客户端私有目录的写权限（`system_server` 仅保留读取 `config.json` 所需的 `app_data_file` 读/搜索权限）。

## 用户触发与返回

打开诊断页面只读取 Hook 文件。用户点击「运行 selfcheck」才会执行以下流程：

1. 客户端记录各配置版本、发起时间和随机请求 ID。
2. 通过标准 `StartActivityForResult` 和显式组件启动 selfcheck 的 `SelfCheckActivity`，action 为 `asia.nana7mi.arirang.selfcheck.action.OBSERVE`。没有 root 命令、后台服务启动或特权身份注入。
3. selfcheck 校验 `callingPackage` 是配套 Arirang 包，按普通运行时权限流程请求缺少的权限，然后运行结构化观测对应的检查。拒绝权限会成为缺少观测，而不会被当成 Hook 故障。
4. 各检查返回首个结果后，selfcheck 将 schema 1 JSON 放入 Activity result 的 `observationReport` extra，设置 `RESULT_OK` 并关闭页面。
5. 客户端校验 schema、数据大小、包名、请求 ID 和时间。配置版本在观测期间或之后变化时，相关功能显示需要重新检查。配置比对全部留在 Arirang。

客户端和 selfcheck 的 ViewModel 保留旋转期间的运行状态。客户端还保存待返回的请求 ID、时间和配置版本，使 Activity 进程重建后能关联系统递送的结果。返回错误、取消、未安装或启动被拒绝都有独立提示；不会自动再启动 selfcheck。

## 协议示例

```json
{
  "schema": 1,
  "requestId": "random-request-id",
  "packageName": "asia.nana7mi.arirang.selfcheck",
  "collectedAt": 1794470400000,
  "observations": [
    { "key": "device_info/model", "values": ["Model"], "problem": "" },
    { "key": "wifi/scanResults", "values": [], "problem": "" },
    { "key": "location/nativeCache/latitude", "values": [], "problem": "unavailable" }
  ]
}
```

字符串数组支持标量、完整集合和传感器样本。集合中的组合身份使用 JSON 数组编码，避免名称中分隔符造成歧义。空列表且没有 problem 表示成功读到空集合；缺少 key 或 problem 非空表示无法确认或受平台/硬件限制。协议限制为 256 KiB、512 个 key，每个 key 唯一，拒绝未来 schema 和非字符串值。大型集合在发送端截断并标记 `truncated`，客户端将其视为不完整证据，避免 Binder 超限让整次观测丢失。身份数据只通过这次 Activity result 返回，Hook 状态文件不写入这些原始观测值；剪贴板探针仅传递按 `requestId` 加盐的 SHA-256 摘要，不传递原文。

## 判断范围

安装成功、降级、失败、跳过和未知是安装证据。当前启动标识无法确认、旧启动文件、生产者明确报告的配置加载失败或未知、旧进程代次快照或配置版本不符都不会作为当前安装成功的证据。缺失的必要层保持未知，即使另一层报告成功。

观测比对只证明 selfcheck 应用及本次调用的接口，覆盖全部 11 项业务功能：
- **设备信息**：`Build.*` 与全局 `resetprop` 属性（含分区级 `ro.product.vendor.*`、`ro.product.system.model`、`ro.product.odm.model`、`ro.board.platform` 及各分区 `fingerprint`）。
- **唯一标识符**：`androidId`、`gaid`、`appSetId`、`widevineDrmId`（检查 Widevine HAL 支持性）与 `tacBySlot`（支持从 `imeiBySlot` 前 8 位推导）。`Build.getSerial()`、`ro.serialno`/`ro.boot.serialno` 与 `getImei(slot)` 在 Android 10+ 仍会执行探测，若被系统权限或 SELinux 拒绝则标记 `platform_restricted`（`RESTRICTED`）；若意外返回非预期值仍立即报告 `MISMATCH`。
- **SIM 卡信息**：`SubscriptionManager`（含 `getPhoneNumber(subId)` 回退）、`TelephonyManager` 主卡字段及 `gsm.sim.operator.*`/`gsm.operator.*` 属性。
- **Wi-Fi**：`WifiManager.connectionInfo`、`ConnectivityManager` `NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` 的 `transportInfo`（并由 `WifiConnectivityHooks` 覆盖 `ConnectivityService` 回调分发路径）、`DhcpInfo` 与扫描列表。
- **蓝牙**：适配器名称、`Settings.Global`/`Settings.Secure` 设备与蓝牙名、已配对列表，以及基于 `BLUETOOTH_SCAN` 的限时 BLE 主动扫描（隐藏模式要求空集，替换模式要求非空子集；无周边广播时标记 `no_signal` 而不误报一致）。
- **定位**：原生缓存/实时/更新与 Fused 缓存/实时/更新 6 个通道，支持按包覆盖与多 Provider 回退。
- **传感器**：隐藏全部、黑名单、注入、非自定义覆盖规则（`TYPED_OVERRIDES`）、厂商关键词替换（`NO_SUBSTRING_CI`）以及全部默认连续/变化型传感器的事件精度；设备上不存在的传感器类型标记 `sensor_absent`。
- **应用列表**：14 个通道，覆盖 `getInstalledApplications`、`getInstalledPackages`、各类 `queryIntent*`（含广播接收器与服务）、`queryContentProviders`、UID 枚举、`getPreferredActivities`、`getPackagesHoldingPermissions` 以及 `pm list packages`（被 `Binder.shellCommand` 拒绝时标记 `platform_restricted`，若可执行且泄露仍报告 `MISMATCH`）。
- **VPN 状态**：`ConnectivityManager` 传输类型、`LinkProperties.interfaceName`、`always_on_vpn_app`/`lockdown` 及 `defaultProxy`/`LinkProperties.httpProxy`。
- **系统设置**：时区 5 通道与语言 5 通道（解析单应用覆盖）。
- **剪贴板**：当策略为 `ALLOW` 或 `DENY` 时，由管理端在不覆写用户现有剪贴板的前提下生成加盐摘要（仅在剪贴板为空时暂存 `EXTRA_IS_SENSITIVE` 临时探针并在返回后清理），`selfcheck` 在获得窗口焦点后读取并返回加盐摘要进行闭环验证；当策略为 `ASK` 时不触发弹窗，标记 `interactive_policy`（`RESTRICTED`）。

仅当某功能存在至少 1 项真实匹配且无任何 `MISMATCH`/`UNKNOWN` 项时，其可观测范围判定为一致（若含 `RESTRICTED` 项，徽章与展开详情均会显式标出受限项数量与具体原因）；若全部项均受限（无真实匹配），结果保持 `RESTRICTED` 并归入“待验证”，绝不误报一致。缺少权限、开关关闭、无外部广播、GMS 不可用、截断或缺失观测均保持 `UNKNOWN` 并展示对应中文/英文/日文原因。

## 已修复的诊断准确性问题（2026-11-30）

以下 5 项历史审查发现的误报均已修复并补充 JVM 回归测试：

1. **概览计数区分验证一致与待验证**：[RuntimeDiagnostics.kt](../app/src/main/java/asia/nana7mi/arirang/data/diagnostics/RuntimeDiagnostics.kt) 的 `FeatureDiagnosticsPolicy.overview` 严格将“验证一致”限定为已启用、无问题、Hook 汇总为 `OK` 且观测为 `MATCH` 的功能；`NOT_RUN`、`PARTIAL`、`NOT_APPLICABLE` 归入“待验证”，未启用功能不计入“验证一致”。
2. **蓝牙扫描配置不再漏检**：[ObservationComparison.kt](../app/src/main/java/asia/nana7mi/arirang/data/diagnostics/ObservationComparison.kt) 在 `!unchangedScanResults` 时生成 `bluetooth/scanResults` 的 `UNSUPPORTED` 期望项，使其结果为 `PARTIAL` 或 `UNKNOWN`，不再误报 `MATCH`。
3. **Xposed 上报真实配置来源、错误与分区版本**：[ConfigStore.kt](../app/src/main/java/asia/nana7mi/arirang/hook/config/ConfigStore.kt) 记录各配置的真实来源、读取错误与显式 `lastModified` 版本，[StatusReporter.kt](../app/src/main/java/asia/nana7mi/arirang/hook/status/StatusReporter.kt) 据此写入 `config` 字段并在配置状态变化时补发；未加载到配置信息时上报 `unknown`，由 [RuntimeDiagnostics.kt](../app/src/main/java/asia/nana7mi/arirang/data/diagnostics/RuntimeDiagnostics.kt) 标记为 `CONFIG_UNKNOWN`。
4. **首页状态卡片不再使用残留 `config.json` 伪造版本或宣称全部正常**：[HomeFragment.kt](../app/src/main/java/asia/nana7mi/arirang/ui/fragment/HomeFragment.kt) 通过 `SubmoduleVersionResolver` 仅采信进程环境变量或当前启动且携带 `moduleVersion` 的状态文档；[StatusCard.kt](../app/src/main/java/asia/nana7mi/arirang/ui/component/home/StatusCard.kt) 文案改为“框架已连接 · 已检测到子模块”。
5. **保留 PID 并显式呈现快照性质**：[RuntimeStatusDocument.kt](../app/src/main/java/asia/nana7mi/arirang/data/status/RuntimeStatusDocument.kt) 解析并保留 `process.pid`，[RuntimeDiagnostics.kt](../app/src/main/java/asia/nana7mi/arirang/data/diagnostics/RuntimeDiagnostics.kt) 检测同生产者跨层旧 PID 代次及管理端自身旧 PID（标为 `STALE_PROCESS`，一次性 `shell` 阶段豁免），[RuntimeStatusScreen.kt](../app/src/main/java/asia/nana7mi/arirang/ui/screen/status/RuntimeStatusScreen.kt) 在每条 Hook 证据下展示安装快照时间与 PID。

## 验证

- JVM 测试覆盖协议边界和往返、缺少/拒绝观测、异常优先级、集合判断、单应用覆盖、模板继承、native 精度等级以及启动标识。
- Android 构建与 Lint 检查两个 APK；native host tests 检查状态词汇/文档协议。
- 真机需安装配套的两个 APK，在首页进入页面，确认打开页面没有启动 selfcheck；点击运行后验证权限允许、拒绝、取消、旋转、未安装和配置修改后的行为。Hook 文件应来自当前启动，旧启动/缺失文件应显示未知。

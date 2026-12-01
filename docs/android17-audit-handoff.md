# Android 17 分支审计与修复交接文档

- **仓库**：`/home/dddqmmx/project/arirang`
- **分支**：`feature/android-17`（merge-base `655536c`，HEAD `9717fce`，另有大量未提交工作区改动）
- **生成时间**：2026-11-30
- **最近更新**：2026-12-01 17:45（Asia/Shanghai）
- **审计范围**：`master..HEAD` 的 9 个已提交 commit + 工作区全部未提交与未追踪变更
- **当前状态**：15 项审计问题（H1–H7、M1–M7、L1）的代码改动已完成，M4 的 `do_inject()` 接线及注入器编译阻塞已修复。回归单测及构建结果见第 4 节；并非每项修复都有专门单测，设备运行时验证尚未包含在本记录中。

---

## 1. 已完成的修复（已落盘，验证范围见第 4 节）

| 编号 | 状态 | 涉及文件 | 已完成改动 |
|---|---|---|---|
| **H1** | 已完成 | `submodule/module/service.sh` | 1. 将 `arirang_worker_main` 的状态等待循环条件从持久目录 `$ARIRANG_STATUS_APP_DIR/*.json` 改为 tmpfs spool（`$ARIRANG_STATUS_SPOOL/{system_server,phone,drm}/status.json`），避免二次开机起在 `i=0` 直接 `break`。<br>2. 在 `service.sh` 前台各早退路径（`ensure_injector`、`LANDING_DIR`、`PIDOF`、`BIND_TARGET`、`already=1`）退出前补充 `arirang_status_relay \|\| :`。 |
| **H2** | 已完成 | `submodule/module/sepolicy.rule` | 新增单行规则 `allow system_server self process execmem`，为脱离 Zygisk/ReZygisk 后的 `system_server` 内联 trampoline 补充 `mprotect` 所需的 SELinux 权限。`neverallow` 是策略构建期约束，运行时拒绝来自生效策略缺少相应 `allow`；该规则由 root 框架动态合并到设备策略，实际生效情况需设备验证。 |
| **H3** | 已完成（已测） | `NativeSystemBridge.kt`、`arirang_system_hook.cpp`、`system_property_spoofer.{hpp,cpp}`、`property_policy.cpp`、`SimSystemPropertyHooks.kt`、`FuckSim.kt` | 1. 在 `system_property_spoofer` 增加线程局部绕过标志及 `NativeSystemBridge.withoutPropertySpoofing`，快照真实属性时同时绕过 Java 与 native/libc 层。<br>2. 新增 `NativeSystemBridge.updateTelephonyProperties` / `nativeUpdateTelephonyProperties` 原子更新运行时 `Config` 的 6 个 `gsm_*` 字段，并在 `property_policy.cpp` 仅当存在非空 `gsm_*` 覆盖时才伪装 `gsm.sim.state`。<br>3. 在 `FuckSim.syncTelephonyPropertiesIfChanged` 同步更新 `NativeSystemBridge`（覆盖 `com.android.phone` 与 `system_server`）。 |
| **H4** | 已完成（已测） | `StatusProducers.kt`、`ConfigStore.kt`、`StatusReporter.kt`、`RuntimeDiagnostics.kt`、各 Hook 模块 `onHook()` | 1. 将 `FuckProcess` 映射调整为 `(core, runtime_config)`。<br>2. 在 `FuckAppLocale`/`FuckSettingsProvider`/`FuckPackageList`/`FuckLocation`/`FuckWifi`/`FuckVpnStatus`/`FuckBluetooth`/`FuckGms` 的 `onHook()` 中预热 `ConfigSpec.store`，并在 `ArirangService` 连接后通过 `Configs.refreshAll()` 刷新并重报。<br>3. `Configs.buildConfigInfo()` 仅在存在 `read-error` 或全部配置失败时设置文档级非 `"none"` 错误，单功能 `unavailable` 不再跨功能传染。<br>4. `HookEvidencePolicy.isRelevantComponent()` 在 `perAppTimeZoneEnabled == false` 时忽略 `NATIVE/app/time_zone`。 |
| **H5** | 已完成（已测） | `submodule/module/lib/status.sh` | 新增纯 POSIX 的 `arirang_status_module_version()` 从 `$MODDIR/module.prop` 读取并校验 `version=`，在 `arirang_status_render()` 中输出 `"moduleVersion"`，打通 `SubmoduleVersionResolver` 的 `SHELL/boot` 回退路径。 |
| **H6** | 已完成（已测） | `app/src/main/java/asia/nana7mi/arirang/hook/location/LocationSpoofing.kt` | 分离 GGA（`[2..9]`）与 RMC（`[2]="A"`, `[3..6]` 经纬度/半球, `[7..8]` 速度/航向）字段写入逻辑，修复 RMC 列错位。 |
| **H7** | 已完成（已测） | `SimSystemPropertyHooks.kt`、`FuckSim.kt` | 1. 改为逐 key 快照缺失的真实属性，避免单 key 提前写入导致其余 5 个 key 无法还原。<br>2. 通过 `writingManagedProperties` 区分自写与真实基带写入，持续追踪最新真实值（覆盖开机早期空串），禁用后清理快照。<br>3. 使用独立锁保护 `syncTelephonyPropertiesIfChanged` 与 `writeProofTelephonyProperties`。 |
| **M1** | 已完成 | `SystemSettingConfigScreen.kt` | 隐藏时区 UI 时保留已有 `timeZoneId`，保存与清除操作不再误删隐藏时区配置。 |
| **M2** | 已完成 | `docs/submodule.md`、`strings.xml`（en/zh-rCN/ja） | 在架构文档及多语言保存提示中补充跨模块 `post-fs-data` 启动顺序说明（首次重启未生效时再重启一次）。 |
| **M3** | 已完成（已测） | `submodule/module/uninstall.sh`（新建）、`submodule/build.gradle.kts`、`submodule/package.sh`、`submodule/module/lib/system_hook.sh`、`submodule/module/post-fs-data.sh`、`submodule/module/service.sh` | 1. 新增 `uninstall.sh` 卸载清理 `/data/misc/arirang` 并纳入打包。<br>2. 在 `system_hook.sh` 拆分出 `arirang_system_hook_cleanup()` 与 `arirang_system_hook_sync_config()`；`post-fs-data.sh` 失败时清理；`service.sh` 解锁后同步更新 `/data/misc/arirang/config.json`。 |
| **M4** | 已完成（已测） | `submodule/src/main/cpp/drm/arirang_injector.cpp`、`injector_policy.hpp`（新建）、`submodule/tests/injector_policy_test.cpp`（新建）、`submodule/tests/CMakeLists.txt` | 1. 在 `do_inject()` 接入优先使用暂停线程栈的临时空间选择，并对齐新调用 SP。<br>2. 最多处理 64 次停顿，仅以 `SIGSEGV && PC == 0` 判定返回；其他致命故障返回错误码 `5`，异步信号继续透传，调试停顿信号抑制。<br>3. 写入字符串前登记原始字节，确保部分写入失败时也能恢复。<br>4. 抽出可在 host 上测试的地址选择与信号策略，补充 8 项回归测试。 |
| **M5** | 已完成（已测） | `GmsReflection.kt` | `successStatus()` 优先匹配 `RESULT_SUCCESS` 及 `statusCode == 0`，退化字符串匹配排除 `"CACHE"` 与 `"CANCELED"`。 |
| **M6** | 已完成 | `BluetoothAdapterHooks.kt`、`BluetoothScanHooks.kt`、`SystemServerHook.kt` | 1. `hookedClasses` 改为线程安全的 `synchronizedSet(newSetFromMap(WeakHashMap()))`。<br>2. `hookAdapterServiceBinder` 与 `hookBluetoothManagerBinder` 先扫描必需方法再安装 Hook，并在 `after` 回调保留 `result == null` 权限拒绝语义。<br>3. `SystemServerHook.onHook` 将 `hookBluetoothManagerWhenPublished()` 放入独立 `runCatching`，避免误复位 `systemReadyHooked`。 |
| **M7** | 已完成 | `GmsAdvertisingIdHooks.kt`、`GmsAppSetHooks.kt` | 1. `GmsAdvertisingIdHooks` 先读 `descriptor = binder?.interfaceDescriptor`，仅在非空且不匹配时早退，`null` 时回退 `data.matchesInterfaceToken(...)`。<br>2. `GmsAppSetHooks.hookCallbackBinderProxy` 增加 `AtomicBoolean` 重复 Hook 防护。 |
| **L1** | 已完成 | `SelfCheckComponents.kt`、`SelfCheckActivity.kt` | 1. `ExportSectionsDialog` 改用稳定检查类名列表作为 `remember` 键，防止实时刷新重置勾选。<br>2. `SelfCheckActivity` 在 `onSaveInstanceState` / `onCreate` 持久化恢复 `pendingExport`。 |

---

## 2. M4 修复细节（已完成）

- `resolve_dlopen_in_target()` 按相同映射对象计算符号地址：先解析 `dlopen`，失败时回退 `__loader_dlopen`，不再将 `libdl.so` 的偏移加到 `linker64` 基址。直接复用 `do_inject()` 已读取的 `maps`，在读取/写入目标临时空间前完成解析，避免重复读取 `/proc/<pid>/maps`，解析失败时不改写目标内存。
- `do_inject()` 先调用 `select_stack_scratch(maps, saved.sp, path_len, &string_addr, &call_sp)`，在暂停线程 SP 下方保留字符串空间，并为 `dlopen` 留出至少 64 KiB 栈余量；空间不足时回退 `find_rw_scratch()`，保留原始 SP。调用 SP 对齐到 16 字节。地址选择策略位于 `injector_policy.hpp`，同时防止长度计算溢出。
- 等待循环最多处理 64 次停顿，每次读取停止信号和寄存器。只有 `SIGSEGV && PC == 0` 才读取 `x0` 作为返回值；其他致命信号记录信号与 PC 并返回 `5`，`dlopen` 返回空指针则返回 `4`。
- 非致命异步信号透传给目标，`SIGSTOP` / `SIGTRAP` 以信号 `0` 恢复执行。达到停顿次数上限时返回 `5`，保留目标暂停状态以便 `PtraceGuard` 恢复寄存器、原始字符串字节并 detach。
- 统一 `ptrace()` 的可变参类型：空地址/数据使用 `nullptr`，`NT_PRSTATUS` 与恢复信号经 `uintptr_t` 转成 `void *`，匹配 Bionic 对地址/数据参数的读取类型。
- 在写入字符串前登记原始字节，部分写入失败也走恢复路径。
- Host 回归测试覆盖栈余量、地址对齐、带标签 SP、回退优先级、映射权限与大小、长度溢出及返回/故障/异步信号分类；不执行真实 ptrace 注入。Scudo 兜底路径的线程竞争与 MTE 风险、真实 HAL 注入仍需设备验证。64 次上限限制的是停顿次数，`waitpid()` 本身没有时间超时。

---

## 3. 静态核查与符号验证记录
- `libarirang_system_hook.so` 的 6 个 JNI 符号（`JNI_OnLoad`、`nativeInstall`、`nativeLookupProperty`、`nativeLookupLongProperty`、`nativeSetThreadBypass`、`nativeUpdateTelephonyProperties`）在 `-fvisibility=hidden` 下均已通过 `llvm-nm -D` 确认导出为 `T`，并通过 `llvm-readelf --dyn-syms` 确认绑定及可见性为 `GLOBAL DEFAULT`。
- 原审计对照 AOSP `art/libnativeloader/library_namespaces.cpp`，确认 `kAlwaysPermittedDirectories` 包含 `/data`。这支持 `System.load("/data/misc/arirang/libarirang_system_hook.so")` 的路径允许性，但不能仅凭 `/data/misc` 的 `system_data_file` 标签断定加载成功；目标文件权限、实际 SELinux 标签及设备策略仍需设备验证。
- `dl_iterate_phdr` 在 Bionic linker 中遍历全局 `solist_get_head()`，跨 linker namespace 可正常解析；`onSystemServerStarting` 晚于 `System.loadLibrary("android_servers")`。
- `ComputerEngine.shouldFilterApplication` 在 3/5/6/7 参重载上 `(PackageStateInternal, int callingUid, ...)` 参数位一致；7 处 `MODE_WORLD_READABLE` 读取均已有 `SecurityException` 回退。
- `StatusProducers.producerFor()` 已同时包含 `"com.android.bluetooth"` 与 `"com.google.android.bluetooth"`（不同包名，非重复项）。

---

## 4. 已补充的单测与验证结果

### 已补充的回归单元测试
1. `submodule/tests/shell/status_test.py`：
   - `test_status_render_includes_module_version_from_module_prop`（H5）
   - `test_system_hook_sync_config_and_cleanup`（M3）
   - `test_uninstall_script_syntax_and_cleanup_logic`（M3）
2. `submodule/tests/property_policy_test.cpp`：
   - `property_policy_reports_a_loaded_sim` 新增断言：清空 6 个 `gsm_*` 字段后不再覆盖 `gsm.sim.state`（H3）
3. `submodule/tests/injector_policy_test.cpp`（M4）：
   - 8 项地址选择和信号策略回归测试，具体覆盖范围见第 2 节；已加入 host CMake 测试目标。
4. `app/src/test/...`：
   - `LocationSpoofingTest.kt`：`$GPRMC` 与 `$GNRMC` `spoofNmea` / `spoofNmeaBuffer` 字段位置及校验和断言（H6）
   - `HookEvidencePolicyTest.kt`：单功能 `unavailable` 不跨功能传染 `CONFIG_ERROR`、关闭 `perAppTimeZoneEnabled` 时忽略旧 `NATIVE/app/time_zone`（H4）
   - `HookStatusRecorderTest.kt`：`FuckProcess` 映射到 `(FeatureIds.CORE, "runtime_config")` 而非 `package_list`（H4）
   - `GmsReflectionTest.kt`：`successStatus()` 存在 `RESULT_SUCCESS_CACHE` 时优先按 `statusCode == 0` / 排除 `CACHE` 返回 `RESULT_SUCCESS`（M5）
   - `SimHookAdaptationTest.kt`：`writeProofTelephonyProperties` 逐 key 快照、通过注入回调模拟 native 绕过、早期空串被真实基带写入升级及禁用后完整还原（H3 / H7）；此测试不执行真实 JNI/libc Hook。

### 当前验证结果（2026-12-01）

逐文件 Shell 检查与 11 项 Shell 测试通过。Gradle wrapper 使用 9.6.0；本机验证使用 Java 21.0.7，`JAVA_HOME=/home/dddqmmx/.local/share/PrismLauncher/java/java-runtime-delta`，`GRADLE_USER_HOME=/home/dddqmmx/project/arirang/.gradle`。App/SelfCheck 单测实际执行通过，Debug APK 构建为 `UP-TO-DATE`；C++ host 测试实际运行通过 145 项（含新增 M4 的 8 项）。注入器已重新编译成功，Submodule 全量打包已通过。第 3 节的 JNI 符号核验保留 2026-11-30 的记录。

17:45 补充复核：修正 `ptrace` 可变参类型、提前解析并复用 `maps`、修正栈空间注释后，8 项注入器策略测试再次通过，`:submodule:packageModule` 重新编译并链接注入器、重新打包成功。App/SelfCheck 与全量 host/Shell 的结果保留 17:16 的验证记录。

| 检查项 | 命令 | 结果 |
|---|---|---|
| Shell 语法检查 | `for script in submodule/module/post-fs-data.sh submodule/module/service.sh submodule/module/uninstall.sh submodule/module/lib/*.sh submodule/package.sh submodule/scripts/*.sh; do sh -n "$script" \|\| exit; done` | **通过（逐文件检查）** |
| Shell 单元测试 | `python3 -m unittest discover -s submodule/tests/shell -p "*_test.py" -v` | **通过（11/11）** |
| App / SelfCheck / Native Host 单测 | `./gradlew :app:testDebugUnitTest :selfcheck:testDebugUnitTest :submodule:hostTests --no-daemon` | **通过（含 C++ host 145/145）** |
| Native Host / Shell CTest | `ctest --test-dir submodule/build/host-tests --output-on-failure` | **通过（2/2 测试目标）** |
| App / SelfCheck Debug APK 构建 | `./gradlew :app:assembleDebug :selfcheck:assembleDebug --no-daemon` | **通过（UP-TO-DATE）** |
| Native 全量构建 | `./gradlew :submodule:buildNative --no-daemon`（由 `packageModule` 依赖执行） | **通过**（注入器重新编译并链接，其余 native 产物无需重编，JNI 符号记录见第 3 节） |
| 注入器 Native 目标编译 | `cmake --build submodule/build/native/arm64-v8a --target arirang_injector` | **通过（重新编译并链接）** |
| Submodule 全量打包 | `./gradlew :submodule:packageModule --no-daemon` | **通过**：`submodule/build/outputs/arirang-submodule.zip`，含更新后的 `bin/arirang_injector` |

### 最终验证命令（已通过）

以下 Java 路径为本机安装位置，换机器时使用对应的 Java 21 安装路径。Gradle 单测、打包与 APK 构建任务本次合并为一次调用。

```bash
set -e
export JAVA_HOME=/home/dddqmmx/.local/share/PrismLauncher/java/java-runtime-delta
export GRADLE_USER_HOME=/home/dddqmmx/project/arirang/.gradle
for script in submodule/module/post-fs-data.sh submodule/module/service.sh submodule/module/uninstall.sh submodule/module/lib/*.sh submodule/package.sh submodule/scripts/*.sh; do
    sh -n "$script"
done
python3 -m unittest discover -s submodule/tests/shell -p "*_test.py" -v
./gradlew :app:testDebugUnitTest :selfcheck:testDebugUnitTest :submodule:hostTests \
    :submodule:packageModule :app:assembleDebug :selfcheck:assembleDebug --no-daemon
```

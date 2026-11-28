# 功能运行状态与主动观测

首页运行状态卡片可进入功能运行状态页面。页面使用现有 Compose Material 3 主题、圆角卡片和横向选项卡，对应首页的 11 个业务功能。每个功能分别显示 Hook 安装状态和 selfcheck 配置比对状态，点击卡片展开进程、层、组件、异常以及预期值/观测值。

## 职责边界

- Hook 安装器只记录安装时的计数和结果；业务回调不依赖诊断页面，也不执行观测或数据比对。
- native 延用现有 schema 1 状态文档、spool 和 root relay，在客户端自己的设备保护目录 `files/<SUBMODULE_CONFIG_DIR>/status/` 落地文件。客户端直接读取自己的目录，不为诊断调用 root。
- Xposed 延用 `IArirangService.reportRuntimeStatus`，只用宿主已有的 Binder 连接。安装后异步上报，连接建立/重连时补发。native/Xposed 待写入队列按 `(layer, producer)` 区分。
- `diagnostics-contract` 是两个 APK 编译时共用的协议源文件，仅定义观测数据和编解码，不依赖配置、业务 Hook 或 root。
- selfcheck 只运行普通应用权限允许的 API，返回各通道的观测数据，不读取 Arirang 配置，不通过特权 IPC 请求配置，也不做配置比对。传感器返回按类型区分的原始样本。
- Arirang 的 `data/diagnostics` 负责读取状态文件、构造配置预期和比对。页面只渲染结果。

## submodule 安装证据与文件交付

native 使用独立的 `status/install_status` 计数策略区分未启用、完全失败、部分成功、完整安装与已知覆盖缺口。设备字段、设备/标识符/SIM 的属性读取、传感器列表和事件精度分别上报。属性层的外部 `getprop` 输出未被替换，即使进程内读取器全部安装，也明确报告降级；DRM 延用 vtable 成功、inline 降级和未安装失败的上报。

传感器/属性安装器保留上次实际结果，重复安装返回缓存证据，避免把已经安装的 Hook 误报成失败。`preServerSpecialize` 的传感器安装也发布文件，兼容不调用后置回调的 Zygisk 环境；后置回调执行时更新为完整结果。配置快照在状态上报中保留，不从已被 move 的配置对象读取。

shell 按设备、标识符、SIM 的 resetprop 阶段分别记录成功/尝试计数；全失败和部分失败单独处理。shell 文档携带配置文档版本和分区版本，boot_id 不可读时使用时钟推导的启动 ID。

root 创建客户端状态目录后设置 app UID/GID 和 0755，避免 umask 077 留下 root 0700 目录。spool 的 SELinux 规则补齐临时文件原子发布需要的 rename/unlink/setattr 和目录 remove_name；早期发布允许 zygote 写入这个专用状态类型。没有为 system_server/radio 开放客户端私有目录。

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

字符串数组支持标量、完整集合和传感器样本。集合中的组合身份使用 JSON 数组编码，避免名称中分隔符造成歧义。空列表且没有 problem 表示成功读到空集合；缺少 key 或 problem 非空表示无法确认。协议限制为 192 KiB、512 个 key，每个 key 唯一，拒绝未来 schema 和非字符串值。大型集合在发送端截断并标记 truncated，客户端将其视为不完整证据，避免 Binder 超限让整次观测丢失。身份数据只通过这次 Activity result 返回，Hook 状态文件不写入这些原始观测值。

## 判断范围

安装成功、降级、失败、跳过和未知是安装证据。当前启动标识无法确认、旧启动文件、配置加载失败或原生配置版本不符都不会作为当前安装成功的证据。缺失的必要层保持未知，即使另一层报告成功。

观测比对只证明 selfcheck 应用及本次调用的接口：包括设备字段、标识符、SIM 配置、Wi-Fi、蓝牙配对列表、定位各通道、传感器列表和精度、应用可见性、VPN 隐藏、时区和语言。定位/系统设置会解析 selfcheck 的单应用覆盖；应用列表会解析默认规则、模板继承及黑白名单，并保留业务规则中的 Android/Arirang/自身豁免；传感器精度按 native 的 1 位、2 位、整数规则判断。

剪贴板缺少受控测试内容时，无法被动证明允许/拒绝/询问策略；蓝牙主动扫描及部分传感器替换配置也缺少足够观测。这些条目明确显示无法验证。没有适用于 selfcheck 的配置规则时单独显示，不声明一致。没有已有 IPC 的 GMS 等进程保持缺少安装上报。实际设备的权限、ROM 和采样范围可能让其他字段无法确认。

## 验证

- JVM 测试覆盖协议边界和往返、缺少/拒绝观测、异常优先级、集合判断、单应用覆盖、模板继承、native 精度等级以及启动标识。
- Android 构建与 Lint 检查两个 APK；native host tests 检查状态词汇/文档协议。
- 真机需安装配套的两个 APK，在首页进入页面，确认打开页面没有启动 selfcheck；点击运行后验证权限允许、拒绝、取消、旋转、未安装和配置修改后的行为。Hook 文件应来自当前启动，旧启动/缺失文件应显示未知。

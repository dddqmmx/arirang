# Hook helper 文件设计与结构

本文说明 `arirang-submodule/src/main/cpp/hook/` 下底层 hook helper 的设计、
职责边界和内部结构：

- `aarch64.cpp`（纯计算）
- `inline_hook.cpp`（机制）
- `symbol_resolver.cpp`
- `vtable_hook.cpp`

它们都服务于 native DRM hook，但层级不同：

- `aarch64.cpp` 只做指令分类和编码，不碰内存，可在 host 上单元测试。
- `symbol_resolver.cpp` 负责在已加载 ELF 中找到目标函数符号。
- `vtable_hook.cpp` 负责扫描数据段并改写 vtable / method-table slot。
- `inline_hook.cpp` 负责机器码入口 patch，以及少数不能用 vtable 方案覆盖的 fallback。

代码结构约束：实现文件中的控制流通过“小函数 + 早返回”压平，单个函数内
不设计超过三层的控制流嵌套。这里的嵌套指业务控制流，例如 `if`、`for`、
`while`、`switch` 等，不把 namespace 和函数定义本身计入。

## 1. `inline_hook.cpp` + `aarch64.cpp`

### 1.1 职责

这一对文件提供 AArch64 机器码级别的入口 hook，并把它拆成“纯计算”和“改内存”
两层：

- `aarch64.cpp`：纯函数。指令分类（PC-relative / BTI / PAC）、分支可达性判断、
  `B` 与 16 字节绝对跳转的编码。不碰内存，不申请页，可以在 host 上编译测试。
- `inline_hook.cpp`：机制。分配近距 relay 页、临时改页权限、原子发布指令补丁、
  构造可回调的原函数桩。

公开接口只有：

```cpp
bool inline_hook_branch(void *target, void *handler, void **out_trampoline);
```

它把目标入口的**一条**可替换指令改写成 `B <relay>`，relay 页内再用
`LDR x16 / BR x16` 跳到任意地址的 handler。`out_trampoline` 收到一个可直接调用
的“原指令回放”桩，handler 由此继续执行原函数。

早期实现还有覆盖 16 字节的 `inline_hook_install`/`inline_hook_install_absolute`。
它们无法把多指令补丁做成原子操作（需要暂停进程内所有线程），在所有调用方都已
迁移到单指令分支 hook 后删除；保留一个“看起来能用、实际会在多线程守护进程里
撕指令”的入口，比没有这个入口更危险。

该文件直接修改可执行代码页，因此风险高于 vtable hook。当前 DRM 主路径应优先
使用 `vtable_hook.cpp`；inline hook 保留为底层 fallback 能力。

### 1.2 核心机器码格式

绝对跳转（relay 页内跳 handler、以及回放桩跳回原函数都用它）：

```text
LDR x16, [pc, #8]
BR  x16
<8-byte absolute address>
```

对应常量（`hook/aarch64.hpp`）：

- `kLdrX16Pc8 = 0x58000050`
- `kBrX16 = 0xd61f0200`
- `kInterpreterJumpSize = 16`

AArch64 单条普通跳转无法覆盖完整 64-bit 地址，所以先用 PC-relative literal load
把地址读进 `x16`（过程调用暂存寄存器，正常的函数入口不会依赖传入的 x16），
再用 `BR x16` 跳转。

`target -> relay` 这一跳仍然只能用单条 `B`，因此 relay 必须落在
`B imm26` 的 ±128 MB 范围内。`aarch64::branch_reachable` / `encode_branch`
负责这个判断和编码，`inline_hook.cpp` 按页向目标两侧探测空页。

### 1.3 relay 页布局

```text
+0   handler 分发桩      AUTIASP/AUTIBSP（可选）+ LDR/BR <handler>
+32  原指令回放桩        [复制的 BTI] [复制的 PAC] <被覆盖的指令> B <target+offset+4>
```

- 若目标入口以 `BTI` 开头，补丁点顺延 4 字节，`BTI` 本身被复制进回放桩，
  这样间接分支落地检查仍然成立。
- 若目标入口随后是 `PACIASP`/`PACIBSP`，补丁点再顺延 4 字节：`PAC` 指令被复制
  进回放桩（原函数返回时仍能正确签名），而分发桩先用对应的 `AUTIASP`/`AUTIBSP`
  验证签名再进入 handler，否则 handler 内的 `RET` 会验证失败。
- 回放桩末尾是一条 `B` 跳回 `target` 中被覆盖指令之后的位置，因此回放桩必须与
  目标处于同一 ±128 MB 区间——relay 探测已经保证了这一点。

### 1.4 PC-relative 指令拒绝策略

回放桩通过“复制被覆盖的指令”实现原函数继续执行。以下指令被复制后会因为 PC
变化而改变语义，因此遇到时拒绝安装（`aarch64::is_pc_relative`）：

- `ADR` / `ADRP`
- `B` / `BL`
- `B.cond`
- `CBZ` / `CBNZ`
- `TBZ` / `TBNZ`
- `LDR literal`

当前实现不做指令重写和重定位。这样能力较保守，但失败模式清晰。

### 1.5 补丁发布顺序

覆盖正在运行进程的指令时，不能随意写 16 字节。这里只写**一条** 32-bit 指令，
并且用 `__atomic_compare_exchange_n` 发布：

1. 目标页临时改成 RWX（保留 EXEC，避免执行到同一页的其它线程崩溃）。
2. 用 `compare_exchange` 把入口指令换成 `B`——对齐的 32-bit 写入对取指是原子的，
   其他线程只会看到完整旧指令或完整新指令。
3. 清 instruction cache。
4. 尝试把目标页恢复成 RX；失败则用 `compare_exchange` 回滚指令并再次恢复，
   并报告失败。

relay 页在发布之前就已经构造完毕并改成 RX，因此新指令一旦可见，它指向的内容
一定已经就绪。`out_trampoline` 同样是先 release store 再改入口，handler 里读它
不会有空窗。

### 1.6 `inline_hook_branch` 数据流

1. 参数与 4 字节对齐校验。
2. `aarch64::is_bti` / `is_pac_prologue` 决定补丁点偏移。
3. 读取被覆盖指令；若需要回放且该指令是 PC-relative，拒绝。
4. 按页向目标两侧探测可用匿名页（`MAP_FIXED_NOREPLACE`），要求
   `aarch64::branch_reachable` 成立。
5. 构造分发桩与回放桩；把 relay 页改成 RX 并清 cache。
6. `aarch64::encode_branch` 编码 `B relay`。
7. 发布 `out_trampoline`，再原子替换入口指令。
8. 失败路径 `munmap` relay，避免泄漏未发布的执行内存。

## 2. `symbol_resolver.cpp`

### 2.1 职责

`symbol_resolver.cpp` 在当前进程已经加载的共享库中查找动态符号：

```cpp
std::vector<ResolvedSymbol> resolve_symbols_by_substring(
    const char *library_path,
    const char *substring);
```

它只做解析，不做加载：

- 不调用普通 `dlopen` 加载新 so。
- 只通过 `dl_iterate_phdr` 遍历已映射对象。
- 匹配库路径时支持完整路径和 basename。
- 只返回 `STT_FUNC` / `STT_GNU_IFUNC` 类型的函数符号。
- 按 mangled name substring 过滤目标函数。

这种设计适合注入到 DRM HAL 后使用：目标 Widevine 库已由进程加载，resolver
只需要观察现有 ELF 状态，避免改变进程加载图。

### 2.2 内部数据结构

`IterContext`：

- `target_path`：调用方传入的目标库路径。
- `substring`：目标函数名片段。
- `results`：收集解析结果的 vector。

`SymbolTables`：

- `symbols`：`.dynsym` 起始地址。
- `strings`：`.dynstr` 起始地址。
- `count`：动态符号数量。

公开返回结构 `ResolvedSymbol` 在头文件中定义，包含：

- `name`：匹配到的符号名。
- `address`：运行时绝对函数地址。
- `library_base`：目标 so 的加载基址。

### 2.3 ELF 解析流程

`phdr_callback` 是 `dl_iterate_phdr` 的回调，流程如下：

1. 用 `path_matches` 判断当前对象是否为目标库。
2. 读取 `dlpi_addr` 作为 load base。
3. 用 `find_dynamic_segment` 找到 `PT_DYNAMIC` 段。
4. 用 `load_symbol_tables` 找到 `DT_SYMTAB` 和 `DT_STRTAB`。
5. 用 `resolve_symbol_count` 计算 dynsym 符号数量。
6. 用 `collect_matching_symbols` 过滤并写入结果。
7. 目标库已处理后返回 `1`，停止继续遍历。

### 2.4 动态指针重定位

`rebase_dynamic_pointer` 处理两类 linker 表现：

- `DT_*` 指针已经是运行时绝对地址。
- `DT_*` 指针仍是相对 load base 的虚拟地址。

判断规则是：

```text
raw < load_base => load_base + raw
raw >= load_base => raw
```

这保留了原实现对 Android linker 差异的兼容性。

### 2.5 符号数量计算

ELF 动态段没有统一字段直接表示 `.dynsym` 数量，因此 resolver 支持两种 hash：

- `DT_GNU_HASH`
  - 读取 bucket 数、symbol offset、bloom size。
  - 找出 bucket 中最大的符号下标。
  - 从 GNU chain 继续走到最低 bit 为 1 的结束项。
  - 最多扫描 `kMaxSymbolsScanned` 项，防止损坏 ELF 导致越界式长循环。
- `DT_HASH`
  - SysV hash 头部第二个字段 `nchain` 就是符号数量。

优先使用 GNU hash；没有 GNU hash 时回退到 SysV hash。

### 2.6 符号过滤

`symbol_name_matches` 负责过滤单个 `Elf64_Sym`：

1. 跳过无名符号。
2. 跳过 `st_value == 0` 的未定义或无效符号。
3. 只接受 `STT_FUNC` 和 `STT_GNU_IFUNC`。
4. 在 `.dynstr` 中取出符号名。
5. 用 `std::strstr` 做 substring 匹配。

匹配成功后，`make_resolved_symbol` 把 `load_base + st_value` 保存为运行时地址。

## 3. `vtable_hook.cpp`

### 3.1 职责

`vtable_hook.cpp` 通过改写数据段中的函数指针 slot 安装 hook：

```cpp
bool vtable_hook_install(
    const char *library_path,
    const char *symbol_substring,
    void *hook,
    std::vector<VtablePatch> *out_patches,
    bool try_relative);
```

它不改机器码，而是在目标库的可读、不可执行映射中扫描：

- 8 字节绝对函数指针 slot。
- 可选的 4 字节 signed relative slot。

这避开了 PAC、函数序言差异和指令重定位问题，是 DRM hook 的主路径。

### 3.2 内部数据结构

`MapEntry` 是 `/proc/self/maps` 的一行摘要：

- `start` / `end`：映射地址范围。
- `readable` / `writable` / `executable`：权限位。
- `path`：映射文件路径。
- `protection`：解码后的 `PROT_*` 掩码，直接交给 `mprotect`。

`ScanStats` 记录一次扫描结果：

- `scanned`：扫描的字节数。
- `patched`：成功改写的 slot 数。

头文件中的 `VtablePatch` 记录可恢复 patch：

- `slot_address`：被改写的 slot 地址。
- `original_function`：原函数绝对地址。
- `slot_type`：`kAbsolute64` 或 `kRelative32`。
- `slot_size`：slot 字节数。

### 3.3 `/proc/self/maps` 解析

`read_self_maps`（`utils/proc_maps.cpp`）用 `fopen(..., "re")` 打开 maps 并按行
读取，每行交给 `parse_maps_line`：

```text
start-end perms offset dev inode path
```

解析后只保存后续扫描需要的字段，路径前导空格在解析时去掉。这个模块同时被
`vtable_hook.cpp` 和 `sensor_vtable_patch.cpp` 使用：两份 maps 解析副本曾经同时
存在，其中一份对页大小、匿名映射和路径尾随空格的假设与另一份不同。

### 3.4 扫描范围

`is_library_data_map` 同时满足三个条件才允许扫描：

1. 映射路径与目标库匹配。
2. 映射可读。
3. 映射不可执行。

不要求映射本来可写，因为真实 vtable 常在 `.data.rel.ro`，重定位完成后会变成
只读。patch 时会临时 `mprotect(PROT_READ | PROT_WRITE)`。

### 3.5 绝对 slot 策略

绝对 vtable slot 是 8 字节函数指针。扫描流程：

1. 按 `sizeof(void *)` 对齐扫描起点。
2. 每 8 字节读取一个候选 slot。
3. 候选值必须等于 resolver 找到的目标函数地址。
4. `looks_like_absolute_vtable_slot` 要求左右相邻 slot 至少一个也指向可执行段。
5. 临时开放页写权限。
6. 记录 `VtablePatch`。
7. 把 slot 写成 hook 函数地址。
8. 如果原页不是 writable，恢复为只读。

邻居检查是关键误 patch 防线：孤立全局函数指针即使刚好等于目标函数，也不会被
当作 vtable slot 改写。

### 3.6 relative slot 策略

relative vtable slot 是 4 字节 signed offset，目标地址计算方式：

```text
destination = slot_address + int32_relative_offset
```

relative 扫描只在以下情况执行：

- 当前符号没有找到任何绝对 slot。
- 调用方允许 `try_relative`。

过滤流程：

1. 按 4 字节对齐扫描。
2. 计算候选 slot 的 destination。
3. destination 必须等于目标函数地址。
4. `looks_like_relative_vtable_slot` 要求邻近 rel32 slot 能解析到可执行段。
5. 计算 `hook_addr - slot_addr`，必须落在 int32 范围内。
6. 临时开放页写权限。
7. 记录 `VtablePatch`。
8. 写入新的 int32 relative offset。
9. 如果原页不是 writable，恢复为只读。

relative 策略故意作为 fallback，因为 blind rel32 扫描更容易命中 `.eh_frame`
或 CFI 数据；邻居检查用于降低误判概率。

### 3.7 页权限策略

`make_slot_writable_if_needed` 只在目标映射原本不可写时调用 `set_page_writable`。
`restore_slot_protection_if_needed` 也只恢复原本不可写的页。这样避免把本来 writable
的 `.data` 页误改成只读。

卸载时 `restore_patch` 会重新打开 slot 所在页写权限，写回原值，再恢复只读。
当前 `VtablePatch` 没有保存原始页权限；这延续了原实现行为。

### 3.8 安装流程

`vtable_hook_install` 的流程：

1. 参数校验。
2. 调用 `resolve_symbols_by_substring` 找目标符号。
3. 打印候选符号日志。
4. 读取 `/proc/self/maps`。
5. 对每个候选符号先调用 `scan_absolute_for_symbol`。
6. 如果绝对 slot 已 patch，跳过 relative 扫描。
7. 如果绝对 slot 未命中且 `try_relative == true`，调用 `scan_relative_for_symbol`。
8. 汇总扫描字节数和 patch 数。
9. 至少 patch 一个 slot 才返回 true。

### 3.9 卸载流程

`vtable_hook_uninstall` 遍历调用方保存的 `VtablePatch`：

- `kAbsolute64`：把 slot 写回原函数指针。
- `kRelative32`：重新计算 `original_function - slot_address`，写回 int32 offset。

任意 patch 恢复失败时返回 false，但会继续尝试恢复后续 patch。

## 4. 三者协作关系

典型 vtable hook 路径：

```text
arirang_drm_hook.cpp
  -> vtable_hook_install(...)
      -> resolve_symbols_by_substring(...)
          -> dl_iterate_phdr + dynsym scan
      -> read_self_maps()
      -> scan absolute slots
      -> optional scan relative slots
      -> write hook address into slot
```

fallback inline hook 路径：

```text
arirang_drm_hook.cpp
  -> inline_hook_branch(...)
      -> aarch64::is_bti / is_pac_prologue / is_pc_relative
      -> aarch64::branch_reachable + page probing
      -> build relay (dispatch stub + replay stub)
      -> mprotect target page
      -> atomic 32-bit publish
```

主线应优先使用 vtable hook，因为它只改数据，不依赖目标函数机器码布局。
inline hook 只应在确实没有可改写函数表时使用。

## 5. 维护注意事项

- 修改 `aarch64.cpp` 时，所有改动都应同时补到 `tests/aarch64_test.cpp`——它是纯函数，
  host 上就能验证编码。
- 修改 `inline_hook.cpp` 时，必须重新检查 instruction cache、页权限和并发写入顺序。
- 修改 `symbol_resolver.cpp` 时，必须保留“不加载新库”的语义。
- 修改 `vtable_hook.cpp` 时，必须先考虑误 patch 风险，再扩大扫描范围。
- 新增扫描策略时，应优先新增小 helper，不把复杂判断塞回公开入口函数。
- 对 relative vtable 的放宽需要设备日志或内存证据支持，不能只靠 substring 命中。


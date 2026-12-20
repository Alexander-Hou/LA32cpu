# 存储子系统接口契约（Spec）

[存储子系统](README.md) · [微架构设计](design.md) · [地址空间映射](../architecture/memory-map.md) · [集成测试](../../test/src/memory/SimMemorySpec.scala)

本文档定义存储子系统的外部接口、握手契约、配置边界与外设编程模型，不涉及内部实现。

---

## 1. 访存总线契约（`MemMasterIO`）

源码：[MemIO.scala](../../src/memory/MemIO.scala)

`MemMasterIO` 从 Master（发起方）视角定义两条独立的 `Decoupled` 通道；Slave 侧使用 `Flipped(new MemMasterIO)`。CPU 核、Cache、交叉开关与全部从设备均复用此接口。

| 通道与字段 | 位宽 | 方向（Master 视角） | 说明 |
| --- | ---: | :---: | --- |
| `req.valid` / `req.ready` | 各 1 | 出 / 入 | 同拍为高（`req.fire`）表示请求被受理 |
| `req.bits.wr` | 1 | 出 | `0` 读，`1` 写 |
| `req.bits.addr` | 32 | 出 | 字节地址 |
| `req.bits.wstrb` | 4 | 出 | 字节写掩码（高有效），位 `i` 对应字节 `wdata[8i+7 : 8i]` |
| `req.bits.wdata` | 32 | 出 | 已按小端字节通道对齐的写数据 |
| `resp.valid` / `resp.ready` | 各 1 | 入 / 出 | 同拍为高（`resp.fire`）表示事务完成 |
| `resp.bits.rdata` | 32 | 入 | 读回整字；当前所有从设备的写响应均为 `0` |

### 必须遵守的四条总线规则

1. **禁止组合环**：Master **不得**让 `req.valid` 组合依赖 `req.ready`。
2. **已受理不可撤销**：一旦 `req.fire` 成立，请求不可中途取消。若流水线因分支误预测或例外冲刷，发起方仍须接收并丢弃对应的 `resp`。
3. **单在途与背靠背**：在 `MemCrossbar` 下，每个主端口最多允许 **1 笔**在途事务；响应握手（`resp.fire`）的**同一拍**允许背靠背发起下一笔请求。
4. **反压保活**：无论读还是写，都以 `resp.fire` 作为事务结束标志；当 `resp.ready = 0` 时，从设备保证维持 `resp.valid` 与 `rdata` 稳定不变。

### 字节写掩码与对齐约定

从设备按小端序以 `wstrb` 决定写入哪些字节，**不根据 `addr[1:0]` 自动移位 `wdata`**。发起方需自行将数据移入对应字节通道；读操作始终返回所在字的完整 32 位，由 LSU 切片扩展。

| 指令 | `addr[1:0]` | `wstrb` | 有效数据位段 |
| --- | :---: | :---: | --- |
| `st.b` | `00` / `01` / `10` / `11` | `0001` / `0010` / `0100` / `1000` | `[7:0]` / `[15:8]` / `[23:16]` / `[31:24]` |
| `st.h` | `00` / `10` | `0011` / `1100` | `[15:0]` / `[31:16]` |
| `st.w` | `00` | `1111` | `[31:0]` |

---

## 2. 地址映射、配置参数与越界语义

源码：[MemConfig.scala](../../src/memory/MemConfig.scala) · 详细地址表：[memory-map.md](../architecture/memory-map.md)

`SoCMemConfig` 是编译期 Scala 配置，默认参数与生成期约束如下：

| 参数 | 默认值 | 约束 | 作用 |
| --- | --- | --- | --- |
| `baseRamRegion` / `extRamRegion` | `0x8000_0000` / `0x8040_0000`，各 `4 MiB` | `sim*RamBytes <= size` | 交叉开关与 Debug 口的逻辑地址窗口 |
| `simBaseRamBytes` / `simExtRamBytes` | 各 `64 KiB` | `>= 4` 且为 2 的幂 | 仿真期每片 SRAM 实际分配的容量 |
| `baseRam*Latency` / `extRam*Latency` | 读、写各 `1` 拍 | `>= 1` | 仿真 SRAM 的读写响应延迟（从 `req.fire` 到首次 `resp.valid`） |
| `uartDataAddr` / `uartStatAddr` | `0xBFD0_03F8` / `0xBFD0_03FC` | 32 位精确匹配 | 直连串口数据与状态寄存器地址 |
| `uartFifoDepth` | `16` | `>= 1` | 串口 RX 与 TX 队列各自深度（字节） |

### 两类越界的外部表现

两者均**读返 `0`、写忽略、不挂死总线**，区别只在延迟：
- **落入 RAM 4 MiB 窗口但超出仿真实际容量**（如默认配置访问 `0x8001_0000`）：由 `MockSRAM` 响应，遵循对应 SRAM 的读写延迟拍数。
- **未命中任何设备**（如 `0x8080_0000`、`0x1C00_0000`）：由 `MemCrossbar` 本地响应，固定下一拍拉高 `resp.valid`。

---

## 3. 串口 MMIO 编程模型（`MockUART`）

源码：[MockUART.scala](../../src/memory/sim/MockUART.scala)

方向以 **CPU 视角** 定义：外部 `uartRx` 注入的字节供 CPU 读，CPU 写入的字节经 `uartTx` 流出。两个寄存器按完整 32 位地址精确匹配，固定 **1 拍**响应：

| 访问 | 地址 | 条件 | 行为与返回值 |
| --- | --- | --- | --- |
| 读 `STATUS` | `uartStatAddr` | — | `bit[0]` = TX 未满可写，`bit[1]` = RX 非空可读，高位为 `0`；无队列副作用 |
| 读 `DATA` | `uartDataAddr` | — | RX 非空时弹出 1 字节并零扩展到 32 位返回；RX 为空时返回 `0` |
| 写 `DATA` | `uartDataAddr` | `wstrb(0) = 1` | 将 `wdata[7:0]` 送入 TX 队列；响应 `rdata = 0`（`wstrb(0) = 0` 时忽略） |
| 写 `STATUS` | `uartStatAddr` | — | 忽略写入；响应 `rdata = 0` |

### 软件接入须知

- **写满不反压总线**：TX 队列已满时写 `DATA` 仍会正常完成总线握手，但该字节会被静默丢弃。发送前必须先轮询 `STATUS[0] == 1`。
- **读空与收到 `0x00` 同返 `0`**：接收前必须先轮询 `STATUS[1] == 1`，不能仅靠 `rdata != 0` 判断是否有数据。

---

## 4. 仿真调试后门（`MemDebugIO`）

源码：[MemDebugIO.scala](../../src/memory/sim/MemDebugIO.scala) · 路由：[SimMemorySys.scala](../../src/memory/sim/SimMemorySys.scala)

供测试平台绕过交叉开关与延迟计数，按真实字节地址直接读写 `BaseRAM` / `ExtRAM`（不支持访问 UART）。不使用 `Decoupled` 握手：

| 信号 | 位宽 | 方向 | 说明 |
| --- | ---: | :---: | --- |
| `en` | 1 | 输入 | 后门使能；拉高时暂停所命中 RAM 的常规请求受理 |
| `wen` | 1 | 输入 | `1` 整字写（4 字节全写），`0` 整字读 |
| `addr` | 32 | 输入 | 32 位真实字节地址（自动路由至 `BaseRAM` 或 `ExtRAM`） |
| `wdata` | 32 | 输入 | 写入的 32 位整字 |
| `rvalid` | 1 | 输出 | 读请求（`en && !wen`）的**下一拍**拉高 |
| `rdata` | 32 | 输出 | 读回的 32 位整字；未命中 RAM 或超容量时返回 `0` |

### 使用约定

1. **写整字**：置 `en = 1, wen = 1` 与目标地址、数据，推进 1 拍即生效。
2. **读整字**：置 `en = 1, wen = 0` 与目标地址，推进 1 拍后在下一拍采样 `rvalid` 与 `rdata`（下一拍可立即撤销 `en`）。
3. **使用时机**：建议在仿真运行前加载镜像、常规访存空闲或运行结束后读回校验；不要在某片 SRAM 处于读响应反压期间穿插调试读（详见 [design.md](design.md#5-集成关注点与已知限制)）。


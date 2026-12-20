# 存储子系统微架构设计（Design）

[存储子系统](README.md) · [接口契约](spec.md) · [集成测试](../../test/src/memory/SimMemorySpec.scala)

本文档说明 `src/memory/` 的分层架构、关键微架构机制、设计取舍及集成时序关注点。外部接口定义与软件编程约束请查 [spec.md](spec.md)。

---

## 1. 分层架构与演进路线

子系统按**是否参与上板综合**严格分为两层，且只允许单向依赖（`memory.sim` → `memory`）：

```mermaid
flowchart LR
  subgraph Core ["上游主设备 (Core / Cache)"]
    imem["imem"]
    dmem["dmem"]
  end

  subgraph Synth ["package memory (可综合底座)"]
    xbar["MemCrossbar<br/>2 Master × 3 Slave"]
  end

  subgraph Sim ["package memory.sim (仿真替身，上板替换)"]
    base["BaseRAM<br/>MockSRAM"]
    ext["ExtRAM<br/>MockSRAM"]
    uart["MockUART<br/>双 FIFO"]
    dbg["SimMemorySys<br/>统一 Debug 选片旁路"]
  end

  imem <-->|"MemMasterIO"| xbar
  dmem <-->|"MemMasterIO"| xbar
  xbar <--> base
  xbar <--> ext
  xbar <--> uart
  dbg -.->|"MemDebugIO"| base
  dbg -.->|"MemDebugIO"| ext
```

- **当前仿真期**：CPU 核 `imem`/`dmem` 直连 `SimMemorySys`，通过配置多拍延迟验证流水线反压。
- **Cache 阶段**：在核与内存系统之间插入 `ICache`/`DCache`，两端统一使用 `MemMasterIO`，内存侧零改动。
- **上板阶段**：保留 `package memory`（`MemIO`、`MemConfig`、`MemCrossbar`），仅将 `memory.sim` 替换为真实异步 SRAM 与物理 UART 控制器。由于 Chisel 按顶层依赖按需展开，上板顶层不例化 `memory.sim` 时，导出的 SystemVerilog 不会包含任何仿真 RTL。

---

## 2. `MemCrossbar`：双视角追踪、优先级仲裁与背靠背交接

源码：[MemCrossbar.scala](../../src/memory/MemCrossbar.scala)

### 无事务 ID 下的双视角归属追踪

`MemMasterIO` 不携带事务 ID，且下一拍主端口可能已更换请求地址，因此交叉开关维护两套互补的状态寄存器，每侧最多允许 **1 笔**在途事务，天然保证严格保序：

| 视角 | 寄存器 | 作用 |
| --- | --- | --- |
| 主端口侧 | `imemPendValid / imemPendSlave`（`dmem` 同理） | 记录主端口正在等哪个目标（含 `sInvalid`），用于选择返回数据 `rdata` |
| 从设备侧 | `*OwnerValid / *OwnerIsDmem`（三从设备各一组） | 记录从设备当前归属 `imem(0)` 还是 `dmem(1)`，用于回送 `resp.ready` |

只有主侧 `PendSlave` 与对应从设备 `OwnerIsDmem` 双向匹配且从设备 `resp.valid` 拉高时，才向对应主端口交付响应。未映射地址（`sInvalid`）只占用主侧 `Pend`，不占用任何从设备，下一拍本地直接返回 `0`。

### 2×3 意图矩阵与 `dmem` 优先

地址译码由 `MemRegion.contains` 完成：先算无符号差值 `offset = addr - base`，再以 33 位比较 `(addr >= base) && (offset < size.U(33.W))`，避免高地址窗口上界回绕 32 位导致误判。

译码后展开为 6 个访问意图（`iWant*` / `dWant*`）：
- **不同从设备**：互不干扰，完全并行。
- **同一从设备冲突**：**`dmem` 优先**（向从设备送 `Mux(dWant*, dmem, imem)`，并在 `imem.req.ready` 中串联 `!dWant*`）。这是因为流水线后端（LSU）若被前端（IFU）阻塞会导致整机死锁，同时也能直接支撑监控程序边从 `BaseRAM` 取指边向 `BaseRAM` 写代码。权衡是若 `dmem` 连续每拍访问同一片 RAM，`imem` 会被持续推迟。

### 同拍交接实现 1 op/cycle 满吞吐

为避免单拍延迟设备退化到每两拍 1 笔，放行条件允许**旧响应握手与新请求受理发生在同一拍**：
- 主侧：`*CanIssue = !*PendValid || *.resp.fire`
- 从侧：`*CanTake = !*OwnerValid || *.resp.fire`

配套的状态更新中 **`when(req.fire)` 优先级高于 `.elsewhen(resp.fire)`**，确保同拍发生交接时直接覆写为新事务归属并保持 `Valid = true`，不会被旧响应的 `resp.fire` 误清零。

以 `BaseRAM`（1 拍延迟）上监控程序写用户代码（`U`）同时取监控指令（`M`）为例：

| 拍 | `imem` 请求 | `dmem` 请求 | 握手与交接 | 响应 | 时钟沿后 `BaseRAM` 归属 |
| :---: | --- | --- | --- | --- | --- |
| N | 读 `M` | 写 `U` | 同访冲突：`dmem` 胜出，`imem` 等待 | — | `dmem` |
| N+1 | 保持读 `M` | — | `dmem` 写响应握手，**同拍交接给 `imem`** | `dmem` 收 `0` | `imem` |
| N+2 | 读 `U` | — | `imem` 读响应握手，**背靠背发下一笔读 `U`** | `imem` 收 `M` | `imem` |
| N+3 | — | — | 无新请求 | `imem` 收 `U` | 空闲 |

---

## 3. `MockSRAM`：多周期模拟、反压保活与后门隔离

源码：[MockSRAM.scala](../../src/memory/sim/MockSRAM.scala)

### 单口小端字节阵列与三态状态机

底层采用 `SyncReadMem(wordCount, Vec(4, UInt(8.W)))`，天然支持 4 位字节写掩码；读写均通过 `sIdle / sWait / sResp` 三态状态机控制：

```mermaid
flowchart LR
  IDLE["sIdle"] -->|"req.fire, latency = 1<br/>当拍访问阵列"| RESP["sResp"]
  IDLE -->|"req.fire, latency > 1<br/>锁存请求, waitCnt = latency − 2"| WAIT["sWait"]
  WAIT -->|"!debug.en, waitCnt > 0"| WAIT
  WAIT -->|"!debug.en, waitCnt = 0<br/>访问阵列"| RESP
  RESP -->|"!resp.fire<br/>首拍转存 holdRdataReg"| RESP
  RESP -->|"resp.fire (无新请求)"| IDLE
  RESP -->|"resp.fire && req.fire<br/>背靠背接下一笔"| RESP
```

- **精确卡拍**：`SyncReadMem` 出数固定耗 1 拍。延迟为 1 时走快路径，第 N 拍受理并访问阵列、第 N+1 拍入 `sResp`；延迟 `L > 1` 时，`waitCnt` 置 `L - 2`，总延迟为 `1 (入 sWait) + (L - 2) (递减) + 1 (访问阵列入 sResp) = L` 拍。
- **反压两段式保活**：进入 `sResp` 首拍时 `respDataFromMem = true`，直接输出 `SyncReadMem` 结果避免多打一拍延迟；若下游未在当拍接收（`!resp.fire`），时钟沿将读数锁存进 `holdRdataReg` 并清零 `respDataFromMem`，此后稳定从 `holdRdataReg` 输出直至握手释放。
- **后门优先权**：`debug.en` 拉高时独占单口阵列执行整字读写，同时拉低 `mem.req.ready` 并冻结 `sWait` 倒计时。顶层 [SimMemorySys.scala](../../src/memory/sim/SimMemorySys.scala) 对后门选片信号打 1 拍寄存器（`dbgReadValidReg` / `dbgSel*Reg`），以对齐 `SyncReadMem` 的 1 拍同步读延迟。

---

## 4. `MockUART`：双 FIFO 与非反压流控取舍

源码：[MockUART.scala](../../src/memory/sim/MockUART.scala)

- 内部用两个 Chisel `Queue(UInt(8.W), fifoDepth)` 分别缓冲 `rxIn → CPU` 与 `CPU → txOut`，配合 `respValidReg / respDataReg` 实现 1 拍延迟、支持反压与背靠背访问。
- **副作用绑定 `req.fire`**：入队（写 `DATA`）与出队（读 `DATA`）只在请求握手拍触发一次；若响应通道被下游反压，响应寄存器保持原值且不会重复操作 FIFO。
- **写满不反压总线**：`canAccept` 只检查响应寄存器是否空闲，不把 `txQueue.enq.ready` 接到 `mem.req.ready`。这样模拟的是真实串口「写满丢字节、需软件先轮询 `STATUS[0]`」的行为，而不是把串口背压传导成 CPU 访存死锁。

---

## 5. 集成关注点与已知限制

1. **交叉开关组合路径（待综合实测）**：`MemCrossbar` 是 `memory` 包下唯一的可综合时序模块，目前尚未接入 [Elaborate.scala](../../src/Elaborate.scala) 跑 Vivado 2019.2 布局布线。其最需关注的路径是：从设备 `resp.valid` / 主端口 `resp.ready` → `*CanTake` / `*CanIssue` → `imem.req.ready`（同时依赖 `dWant*`）。冲击高频（≥ 180 MHz）接入整核时，应评估该跨模块组合路径，必要时在 Cache 或核侧边界打拍隔离。
2. **`MockSRAM` 反压首拍与 Debug 读竞争**：若 `MockSRAM` 处于 `sResp` 首拍（`respDataFromMem = true`）且下游正在反压时突然插入 `debug` 读，两者会共用单口 `SyncReadMem` 读输出。仿真期应仅在运行前/后或空闲期使用 `debug` 后门。
3. **测试边界**：[SimMemorySpec.scala](../../test/src/memory/SimMemorySpec.scala) 已覆盖跨片并行满吞吐、同片 `dmem` 优先、字节掩码、多周期延迟与反压、串口正常收发、越界地址及随机并发对拍；`MockUART` 的 TX 写满丢弃与 RX 读空返 0 尚未建专项边界用例。

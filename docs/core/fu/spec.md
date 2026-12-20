# 功能单元接口契约（FU Spec）

[处理器核心](../README.md) · [FU 源码目录](../../../src/core/fu/) · [单元测试目录](../../../test/src/core/fu/)

本文档面向集中定义 `core.fu` 全部 6 个功能单元的端口协议、操作码编码、时序/握手契约与易错边界，不涉及内部电路实现。各单元的微架构与 Vivado 综合实测见对应设计页。

---

## 总览

| 单元 | 时序模型 | 握手 / 冲刷 | 源码 | 设计页 |
| --- | --- | :---: | --- | --- |
| `Decoder` | 组合单周期 | 无 | [Decoder.scala](../../../src/core/fu/Decoder.scala) | [Decoder.md](Decoder.md) |
| `ImmGen` | 组合单周期 | 无 | [ImmGen.scala](../../../src/core/fu/ImmGen.scala) | [ImmGen.md](ImmGen.md) |
| `ALU` | 组合单周期 | 无 | [ALU.scala](../../../src/core/fu/ALU.scala) | [ALU.md](ALU.md) |
| `BRU` | 组合单周期 | 无 | [BRU.scala](../../../src/core/fu/BRU.scala) | [BRU.md](BRU.md) |
| `Multiplier` | 3 级全流水（1 笔/拍） | `Decoupled` + `flush` | [Multiplier.scala](../../../src/core/fu/Multiplier.scala) | [Multiplier.md](Multiplier.md) |
| `Divider` | 多周期迭代（4～20 拍，非流水） | `Decoupled` + `flush` | [Divider.scala](../../../src/core/fu/Divider.scala) | [Divider.md](Divider.md) |

---

## 1. 译码与立即数（`Decoder` & `ImmGen`）

### `Decoder` 接口

输入：`io.in.inst [31:0]`（32 位 LA32R 指令字，覆盖 62 条非浮点、非 TLB 基准与特权指令）。

| 输出字段 | 位宽 | 含义与接入约定 |
| --- | :---: | --- |
| `instSupported` | 1 | 是否命中支持的指令；**为 `0` 时必须由 IDU/EXU 拦截报非法指令（`INE`）**，不得依据零值 `fuType`/`fuOp` 发起执行 |
| `fuType` | 3 (`FuType`) | 目标功能单元：`ALU` / `MUL` / `DIV` / `BRU` / `LSU` / `CSR` / `SYS` |
| `fuOp` | 4 | 单元内操作码（各单元局部编码，须与 `fuType` 搭配解释） |
| `immType` | 3 (`ImmType`) | 立即数格式，直接送往 `ImmGen.io.in.immType` |
| `src1IsPc` | 1 | `1` 选当前指令 `PC`，`0` 选 `GR[rj]` |
| `src2IsImm` | 1 | `1` 选立即数 `imm`，`0` 选第二源寄存器（**与 `rs2En` 不互斥**，如 `ST.W`/`SC.W` 两者同为 `1`） |
| `rs1En` / `rs1Addr` | 1 / 5 | 源寄存器 1 读使能与编号（固定取 `inst[9:5]` 即 `rj`） |
| `rs2En` / `rs2Addr` | 1 / 5 | 源寄存器 2 读使能与编号（条件分支、`ST.*`/`SC.W`、`CSRWR`/`CSRXCHG` 取 `rd`，其余取 `rk`） |
| `regWen` / `rdAddr` | 1 / 5 | 写回使能与目的编号（通常取 `rd`，`BL` 固定为 `r1`，`RDCNTID.W` 取 `rj`；**目的为 `r0` 时 `regWen` 已强制置 `0`**） |

各 `FuType` 对应的 4-bit `fuOp` 枚举成员：
- `ALU`（`ALUOp`, 12）：`ADD, SUB, SLT, SLTU, AND, OR, XOR, NOR, SLL, SRL, SRA, COPY_B`
- `MUL`（`MulOp`, 3）：`MUL, MULH, MULHU`
- `DIV`（`DivOp`, 4）：`DIV, MOD, DIVU, MODU`
- `BRU`（`BRUOp`, 9）：`BEQ, BNE, BLT, BGE, BLTU, BGEU, B, BL, JIRL`
- `LSU`（`LSUOp`, 11）：`LD_B, LD_H, LD_W, LD_BU, LD_HU, ST_B, ST_H, ST_W, PRELD, LL_W, SC_W`
- `CSR`（`CSROp`, 6）：`RD, WR, XCHG, RDCNTVL, RDCNTVH, RDCNTID`
- `SYS`（`SYSOp`, 7）：`SYSCALL, BREAK, ERTN, IDLE, DBAR, IBAR, CACOP`

### `ImmGen` 接口

输入：`io.in.inst [31:0]`、`io.in.immType (ImmType, 3b)`；输出：`io.out.imm [31:0]`。

| `ImmType` | 扩展与移位语义 | 典型指令 |
| --- | --- | --- |
| `NONE` | 固定输出 `0` | 三寄存器运算 |
| `UI5` | 零扩展 `inst[14:10]` | `SLLI.W` / `SRLI.W` / `SRAI.W` |
| `UI12` | 零扩展 `inst[21:10]` | `ANDI` / `ORI` / `XORI` |
| `SI12` | 符号扩展 `inst[21:10]` | `ADDI.W` / `SLTI` / **`SLTUI`** / 普通访存 / `PRELD` / `CACOP` |
| `SI14` | 符号扩展 `(inst[23:10] << 2)` | `LL.W` / `SC.W` |
| `OFFS16` | 符号扩展 `(inst[25:10] << 2)` | 条件分支 / `JIRL` |
| `OFFS26` | 符号扩展 `({inst[9:0], inst[25:10]} << 2)` | `B` / `BL` |
| `SI20` | `{inst[24:5], 12'b0}` | `LU12I.W` / `PCADDU12I` |

- **接入须知**：`SI14`、`OFFS16`、`OFFS26` 的输出已经是**字节偏移（已左移 2 位）**，下游 `BRU` / `LSU` 不得再次移位；`SLTUI` 的立即数按**符号扩展**生成，仅比较方式为无符号。

---

## 2. 组合单周期执行单元（`ALU` & `BRU`）

两模块内部均无寄存器与握手信号，输入稳定后当拍组合输出结果。

### `ALU` 接口

| 端口 | 方向 | 位宽 | 说明 |
| --- | :---: | :---: | --- |
| `io.in.src1` | 入 | 32 | `GR[rj]` 或 `PC`（`PCADDU12I`） |
| `io.in.src2` | 入 | 32 | `GR[rk]` 或 `ImmGen` 输出 |
| `io.in.op` | 入 | 4 (`ALUOp`) | 12 种运算类型 |
| `io.out.result` | 出 | 32 | 32 位运算结果 |

- **语义约束**：`ADD` / `SUB` 截断低 32 位，不触发溢出例外；`SLL` / `SRL` / `SRA` 仅取 `src2[4:0]` 作为移位量；`SLT` / `SLTU` 输出零扩展的 1 位比较结果；`COPY_B` 直接输出 `src2`（用于 `LU12I.W`）。

### `BRU` 接口

| 端口 | 方向 | 位宽 | 说明 |
| --- | :---: | :---: | --- |
| `io.in.src1` / `src2` | 入 | 各 32 | `src1 = GR[rj]`（比较左值 / `JIRL` 基址），`src2 = GR[rd]`（比较右值） |
| `io.in.pc` / `imm` | 入 | 各 32 | 当前分支指令 PC / `ImmGen` 输出的字节偏移 |
| `io.in.op` | 入 | 4 (`BRUOp`) | 6 种条件分支 + `B` / `BL` / `JIRL` |
| `io.in.rs1Addr` / `rdAddr` | 入 | 各 5 | `rj`、`rd` 编号，仅用于按 ABI 区分 `JIRL` 的 `brType` |
| `io.in.pred.{taken, target}` | 入 | 1 / 32 | 前端 BPU 预测信息；**未接 BPU 时固定喂 `taken = false, target = 0`** |
| `io.out.result` | 出 | 32 | 固定为 `pc + 4`（供 `BL` / `JIRL` 写回链接寄存器） |
| `io.out.taken` | 出 | 1 | 实际是否跳转 |
| `io.out.target` | 出 | 32 | 实际跳转目标（`JIRL` 以 `src1` 为基址，其余以 `pc` 为基址；**保留低 2 位不掩码**） |
| `io.out.brType` | 出 | 3 (`BranchType`) | `COND` / `JUMP` / `CALL` / `ICALL` / `RET` / `INDIRECT`（供 BPU 训练） |
| `io.out.mispredict` | 出 | 1 | 预测错误标志（**须由 EXU 以有效分支指令门控后再触发冲刷**） |
| `io.out.redirectTarget` | 出 | 32 | 正确下一条 PC（`taken ? target : pc + 4`） |

- **异常边界**：`JIRL` 产生的非 4 字节对齐目标原样输出在 `target` / `redirectTarget` 上，由取指侧（IFU）检查并上报 `ADEF`。

---

## 3. 多周期与流水执行单元（`Multiplier` & `Divider`）

两模块采用一致的双向 `Decoupled` + 同步冲刷接口：
- 输入：`io.in: Flipped(Decoupled({src1[31:0], src2[31:0], op}))`、`io.flush: Input(Bool())`
- 输出：`io.out: Decoupled({result[31:0]})`

### 共同握手与冲刷规则

1. **同步冲刷（`io.flush = 1`）**：当拍立即拉低 `io.in.ready`（拒绝新请求）与 `io.out.valid`（屏蔽当前结果），时钟沿清除内部全部在途状态。
2. **输出反压（`io.out.ready = 0`）**：结果已就绪但下游未接收时，保持 `io.out.valid` 与 `io.out.bits.result` 稳定不变，直至 `io.out.fire` 或 `io.flush`。

### 关键时序与行为差异

| 维度 | `Multiplier`（`MulOp`, 2b） | `Divider`（`DivOp`, 2b） |
| --- | --- | --- |
| 覆盖指令 | `MUL` (`MUL.W`)、`MULH` (`MULH.W`)、`MULHU` (`MULH.WU`) | `DIV` (`DIV.W`)、`MOD` (`MOD.W`)、`DIVU` (`DIV.WU`)、`MODU` (`MOD.WU`) |
| 并发度与吞吐 | **3 级全流水**，无反压时每拍可接 1 笔、交 1 笔 | **非流水**（运算期间 `in.ready = 0`），一次仅 1 笔 |
| 延迟（第 N 拍 `in.fire`） | 固定 **N + 3** 拍首次 `out.valid` | **N + 4 ～ N + 20** 拍首次 `out.valid`（取决于前导零跳过数） |
| 背靠背能力 | 允许背靠背连续输入；末级空时即使 `out.ready = 0` 前两级仍推进 | **`out.fire` 当拍不可接新请求**，最早下一拍回到空闲态再受理 |
| 特殊边界 | 无溢出例外 | **除零不触发例外**（商返 `0xFFFF_FFFF`、余数返原被除数）；有符号 `0x8000_0000 ÷ (-1)` 返回商 `0x8000_0000`、余数 `0`；有符号商向零截断，余数与被除数同号 |

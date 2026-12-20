# Decoder（指令译码器）

[核心模块](../README.md) · [FU 接口契约](spec.md#decoder-接口) · [源码](../../../src/core/fu/Decoder.scala) · [单元测试](../../../test/src/core/fu/DecoderSpec.scala)

纯组合平面查表译码器，覆盖 LA32R 基准指令集（不含浮点与 TLB/MMU）共 **62 条指令**。所有规则互斥并行匹配，通过按位 OR 合并直接生成功能单元路由、4 位局部操作码与寄存器读写控制，无优先级链开销。

## 内部数据通路

[指令编码表](../../../src/common/Instructions.scala) 用 `BitPat` 给出位匹配模板，译码器将其与 `Rule` 规则表配对，经 `anyOf`（布尔属性 OR）和 `bitsOf`（多位编码逐位 OR）直接归约输出：

```mermaid
flowchart LR
    I["32 位指令"] --> PAT["62 条编码规则<br/>互斥并行匹配"]
    I --> F["直接切片<br/>rj、rk、rd"]
    F -->|rj 消歧| PAT
    PAT -->|任一命中| V["instSupported"]
    PAT --> BOOL["anyOf 布尔 OR"]
    PAT --> BITS["bitsOf 逐位 OR"]
    BITS --> FU["fuType / fuOp / immType"]
    BOOL --> SRC["读使能、操作数来源"]
    BOOL --> SEL["寄存器编号选择"]
    F --> SEL
    SEL --> ADDR["rs1Addr / rs2Addr / rdAddr"]
    SEL -->|rdAddr != r0| W["regWen"]
    BOOL -->|writesGpr| W
```

## 平面无优先级 OR 合并与重叠编码消歧

采用按位 OR 合并（而非 `MuxCase` 优先级树）能将控制逻辑压缩到 4 级 LUT，但前提是**任意 32 位指令至多命中一行**——否则两行局部操作码按位 OR 会拼出错误编码，调整表项顺序也无法修复。

原始 `BitPat` 中有两组前缀重叠，译码器通过附加 `rj` 字段条件在匹配阶段直接收紧实现严格互斥：

| 编码组 | 附加条件 | 唯一命中规则 |
| --- | --- | --- |
| CSR 访问（`00000100...`） | `rj = 0` / `rj = 1` / `rj(4, 1).orR` (`rj ≥ 2`) | `CSRRD` / `CSRWR` / `CSRXCHG` |
| 计数器低位与 ID | `rj = 0` / (`rd = 0 && rj.orR`) | `RDCNTVL.W`（写 `rd`）/ `RDCNTID.W`（写 `rj`） |

例：`0x0000_6000`（`rj=0, rd=0`）仅命中 `RDCNTVL.W`（合法，写 `r0` 被屏蔽）；`0x0000_6021`（`rj=1, rd=1`）两条均不命中，拉低 `instSupported`。

## 非常规寄存器字段映射

`rj`/`rk`/`rd` 切片始终存在，但不同指令的读写意图差异较大（`—` 表示该口未使能）：

| 指令 | 读口 1 (`rs1`) | 读口 2 (`rs2`) | 写回 (`rdAddr`) | 特殊点 |
| --- | :---: | :---: | :---: | --- |
| `BEQ`～`BGEU` | `rj` | **`rd`** | — | 比较 `rj` 与 `rd`，`rk` 位段属偏移量 |
| `ST.B/H/W` | `rj` | **`rd`** | — | 同时拉高 `src2IsImm`（算地址）与 `rs2En`（读待存数据） |
| `SC.W` | `rj` | **`rd`** | `rd` | 读 `rd` 作为待存数据，再向 `rd` 写回成功标志 |
| `CSRWR` / `CSRXCHG` | — / `rj` | **`rd`** | `rd` | `rd` 同时提供写入值并接收 CSR 旧值 |
| `BL` | — | — | **`r1`** | 固定写链接寄存器 `r1` |
| `RDCNTID.W` | — | — | **`rj`** | 目的寄存器编号在 `rj` 而非 `rd` |

写 `r0` 时仅关闭 `regWen`，不影响指令本身执行（如 `JIRL r0, r1, 0` 仍跳转、`SC.W` 仍访存）。未命中任何规则时，`instSupported` 与全部读写使能均归零。

## 综合与布局布线

基于 Vivado 2019.2（目标器件 Artix-7 `xc7a200tfbg676-2`），分别统计模块本体的无上下文（OOC）综合资源，以及在输入、输出端口加拍后按 **200 MHz（5.000 ns）** 约束完成布局布线的实测结果：

| Slice LUTs（OOC / 布线后） | 模块本体 FFs | 物理 Slices（含边界寄存器） | 专用原语 | 动态功耗 @200MHz |
| --- | ---: | --- | --- | ---: |
| 152 / **156**（0.12%） | 0 | **46**（0.14%） | `CARRY4` × 0，`MUXF7` × 0，`DSP48E1` × 0 | 4 mW |

| WNS / WHS | 关键路径延迟（逻辑 / 布线） | 关键路径级数 | 折算最高频率 | 最差路径 |
| --- | --- | --- | ---: | --- |
| **+0.991 ns** / +0.182 ns | **3.964 ns**（27.6% / 72.4%） | 4 级（最高 4 级） | **249.4 MHz** | `inst` → 并行规则匹配与按位或归约 → `regWen` / `fuOp` |

- **低开销精确译码**：62 条指令的平面匹配与 `instSupported` 非法编码识别仅占用 156 个 LUT（全芯片 0.12%），所有控制信号不超过 4 级 LUT，`rs1Addr` 则为 0 级纯连线。
- **译码级联提示**：在译码级内部，`immType` 送往 [ImmGen](ImmGen.md)、`rs2Addr` 送往异步读寄存器堆会形成串行路径。100～160 MHz 目标下可直接单拍串联；若冲击 200 MHz 以上，可仅凭指令高 8 位主操作码为 `rs2Addr` 做 1 级快速粗译码，并并行预译码 `immType` 以压缩级联延迟。

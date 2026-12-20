# Divider（除法运算单元）

[核心模块](../README.md) · [FU 接口契约](spec.md#3-多周期与流水执行单元multiplier--divider) · [源码](../../../src/core/fu/Divider.scala) · [单元测试](../../../test/src/core/fu/DividerSpec.scala)

面向 XC7A200T 时序拆拍设计的 **Radix-4 + Early-Out** 非流水迭代除法器：通过拆出 `sIdle / sAbs / sPrep / sCalc / sFix / sDone` 六态确保每拍最多一条 `CARRY4` 进位链，在每轮确定 2 位商（最多 16 轮）的同时跳过被除数前导全零分组以加速小整数运算。

## 状态机与迭代数据通路

```mermaid
flowchart LR
    IDLE["sIdle<br/>锁存原始输入"] -->|in.fire| ABS["sAbs<br/>取幅值、记符号"]
    ABS --> PREP["sPrep<br/>特例快退 / 对齐 / 算 3D"]
    PREP -->|正常| CALC["sCalc<br/>三路并行试减, 每拍 2 位商"]
    CALC -->|cntReg > 0| CALC
    CALC -->|cntReg = 0| FIX["sFix<br/>恢复符号、锁存 resReg"]
    PREP -->|dReg = 0 或 aReg < dReg| FIX
    FIX --> DONE["sDone<br/>保活输出"]
    DONE -->|!out.fire| DONE
    DONE -->|out.fire| IDLE
```

注：图中省略公共冲刷路径：任意状态下 `io.flush = 1` 都会当拍屏蔽 `in.ready` 与 `out.valid`，时钟沿直接回 `sIdle`。

### Radix-4 三路并行试减

```mermaid
flowchart LR
    R["rReg (上轮余数)"] --> T["34 位临时余数 T = 4R + x"]
    A["aReg[31:30] (最高 2 位)"] --> T
    T --> S1["T − D"]
    T --> S2["T − 2D"]
    T --> S3["T − 3D (d3Reg)"]
    T -->|均借位| PICK["按 3D > 2D > 1D > 0 择优"]
    S1 --> PICK
    S2 --> PICK
    S3 --> PICK
    PICK --> Q["2 位商 q 移入 aReg 低端"]
    PICK --> REM["新余数写回 rReg"]
```

- **预先备好 `3D`**：`sPrep` 提前计算 `d3Reg = D + 2D`（34 位），避免迭代拍内串联加法与减法；`sCalc` 用 35 位无符号减法并行试减 `1D`/`2D`/`3D`，最高位为 0 表示未借位，按 `3D > 2D > 1D > 0` 优先级选出 2 位商和新余数。
- **被除数与商共用 `aReg`**：每轮从 `aReg` 高端移出 2 位被除数、低端移入 2 位商，省去单独的 32 位商寄存器。

## Early-Out 提前结束与延迟公式

`sPrep` 以 **2 bit 为粒度**统计被除数幅值的前导全零分组数 `skipPairs`，将 `aReg` 左移 `2 × skipPairs` 位使首组非零位对齐到 `aReg[31:30]`，并设迭代次数 `K = 16 − skipPairs`（`cntReg = 15 − skipPairs`）。当 `dReg == 0` 或 `aReg < dReg` 时直接走 `K = 0` 快退路径进 `sFix`。

- **延迟推导**：设第 `N` 拍 `in.fire`，依次经 `sAbs (N+1)` → `sPrep (N+2)` → `sCalc (K 拍)` → `sFix (N+3+K)` → `sDone (N+4+K)`，因此首次 `out.valid` 出现在 **`N + 4 + K` 拍**（`K ∈ [0, 16]`，即 `N+4`～`N+20`）。
  - 例：`1000 ÷ 10`（`1000` 前 11 组全零）仅需 `K = 5` 轮迭代，`N + 9` 拍出数。
- **非背靠背退出**：`sDone` 在 `out.fire` 后先回 `sIdle`，因此输出握手当拍不接新请求，最早在下一拍受理。

## 有符号与边界处理

`sAbs` 将有符号操作数转成无符号幅值并记录 `qNegReg = aNeg ^ dNeg`、`rNegReg = aNeg`，`sFix` 恢复符号后锁存到 `resReg`：
- **除零（`dReg == 0`）**：`sPrep` 优先置商为 `0xFFFF_FFFF`、余数为原被除数幅值并**清零 `qNegReg`**（保证负数除以 0 的商仍为 `0xFFFF_FFFF`、余数恢复为原负数），不触发例外。
- **有符号溢出边界（`0x8000_0000 ÷ (-1)`）**：`-0x8000_0000` 在 32 位无符号幅值下恰为 `2³¹`，正常迭代得商 `0x8000_0000`、余数 `0`，符号恢复截断低 32 位仍为 `0x8000_0000`。

## 综合与布局布线

基于 Vivado 2019.2（目标器件 Artix-7 `xc7a200tfbg676-2`），分别统计模块本体的无上下文（OOC）综合资源，以及在输入、输出端口加拍（测试包装占 104 个触发器、0 个 LUT）后按 **200 MHz（5.000 ns）** 约束完成布局布线的实测结果：

| Slice LUTs（OOC / 布线后） | 模块本体 FFs | 物理 Slices（含边界寄存器） | 专用原语 | 模块动态功耗 @200MHz |
| --- | --- | --- | --- | ---: |
| 589 / **595**（0.44%） | **173**（0.06%） | **182**（0.54%） | `CARRY4` × 64（0.19%），`DSP48E1` × 0 | 9 mW |

| WNS / WHS | 关键路径延迟（逻辑 / 布线） | 关键路径级数 | 折算最高频率 | 最差路径 |
| --- | --- | --- | ---: | --- |
| **+0.213 ns** / +0.130 ns | **4.786 ns**（31.5% / 68.5%） | 7 级（`sCalc` 最高 13 级） | **208.9 MHz** | `sPrep` 态：`aReg` → `aReg < dReg` 进位链 → 桶形移位清零选择 → `aReg` |

- **资源构成与边界隔离**：64 个 `CARRY4` 由三路补码取负（24 个）、`sPrep` 幅值比较与 `3D` 预加（13 个）及 `sCalc` 三路 35 位并行试减（27 个）组成，不占用 DSP。得益于 `sIdle` 直接锁存输入、`sFix` 锁存 `resReg`，输入边界余量达 `+1.405 ns`、输出边界余量达 `+3.512 ns`，不会拖累执行级前递或写回通路。
- **内部时序特征**：`sCalc` 的 35 位试减进位链依托垂直专用走线，在 200 MHz 下余量超过 `+0.374 ns`；实测最紧路径落在 `sPrep` 态（布线延迟占 68.5%），原因是 `aReg < dReg` 的比较结果直接扇出控制 32 位桶形移位多路器。若需进一步提频，可将 `aReg < dReg` 锁存为 1 位标志延后到 `sFix` 清零商值，无需增加拍数即可消除该高扇出路径。


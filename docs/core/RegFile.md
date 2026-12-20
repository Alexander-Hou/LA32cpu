# RegFile（通用寄存器堆）

[核心模块](./README.md) · [源码](../../src/core/RegFile.scala) · [测试](../../test/src/core/RegFileSpec.scala)

32 × 32 位通用寄存器堆（`r0 ~ r31`），支持异步组合读、时钟上升沿同步写，并支持多读写口参数化扩展（单发射 `2R1W` / 双发射 `4R2W`）。

```mermaid
flowchart LR
  clk(["clock (1b)"])
  rst(["reset (1b)"])
  raddr(["io.read(i).addr [4:0]"])
  wen(["io.write(j).en (1b)"])
  waddr(["io.write(j).addr [4:0]"])
  wdata(["io.write(j).data [31:0]"])

  subgraph RegFile ["RegFile (readPorts=2, writePorts=1, resetRegs=true)"]
    direction TB
    gpr["32 x 32-bit GPR (r0 恒为 0, 忽略写 r0)"]
    rw["组合读 / 上升沿同步写 (多写口同址后序优先)"]
  end

  rdata(["io.read(i).data [31:0]"])

  clk --> RegFile
  rst -- "resetRegs=true 时清零" --> RegFile
  raddr -- "i = 0..readPorts-1" --> RegFile
  wen -- "写使能" --> RegFile
  waddr -- "j = 0..writePorts-1" --> RegFile
  wdata -- "写入数据" --> RegFile
  RegFile -- "读出数据 (r0 恒 0)" --> rdata
```

- **参数说明**：`readPorts`（默认 `2`）与 `writePorts`（默认 `1`）控制读写端口数；`resetRegs`（默认 `true`）控制是否在复位时清零 `r1 ~ r31`（仿真推荐 `true`，综合可选 `false`）。

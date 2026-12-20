# 存储子系统

[文档导航](../README.md) · [地址空间映射](../architecture/memory-map.md) · [源码目录](../../src/memory/) · [集成测试](../../test/src/memory/SimMemorySpec.scala)

存储子系统在仿真阶段还原龙芯杯实验板拓扑：`imem`、`dmem` 经 `2×3` 交叉开关共享 `BaseRAM`、`ExtRAM` 与直连 `UART`，并为后续接入 Cache 与上板替换真实外设预留统一总线。

## 文档入口

| 文档 | 内容 |
| --- | --- |
| **[接口契约（Spec）](spec.md)** | `MemMasterIO` 握手规则、字节掩码、配置参数、串口寄存器与 `MemDebugIO` 用法 |
| **[微架构设计（Design）](design.md)** | `memory` / `memory.sim` 分层、交叉开关仲裁与背靠背交接、`MockSRAM` 延迟与反压保活、集成时序关注点 |

## 源码清单

| 分层 | 文件 | 职责 |
| --- | --- | --- |
| 可综合底座（`package memory`） | [MemIO.scala](../../src/memory/MemIO.scala) | 统一访存接口 `MemMasterIO` |
| 可综合底座（`package memory`） | [MemConfig.scala](../../src/memory/MemConfig.scala) | 地址空间与延迟参数 `SoCMemConfig` |
| 可综合底座（`package memory`） | [MemCrossbar.scala](../../src/memory/MemCrossbar.scala) | `2×3` 交叉开关（跨片并行、同片 `dmem` 优先、背靠背满吞吐） |
| 仿真环境（`package memory.sim`） | [SimMemorySys.scala](../../src/memory/sim/SimMemorySys.scala) | 仿真顶层封装与跨片 Debug 路由 |
| 仿真环境（`package memory.sim`） | [MemDebugIO.scala](../../src/memory/sim/MemDebugIO.scala) | 仿真后门整字读写接口 |
| 仿真环境（`package memory.sim`） | [MockSRAM.scala](../../src/memory/sim/MockSRAM.scala) | 单口字节掩码、可配延迟仿真 SRAM |
| 仿真环境（`package memory.sim`） | [MockUART.scala](../../src/memory/sim/MockUART.scala) | 双 FIFO 仿真直连串口 |

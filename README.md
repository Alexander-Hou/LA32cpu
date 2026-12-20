# LA32cpu

基于 Chisel 7（Mill 构建）实现的龙架构 32 位精简版（LoongArch32R）处理器核，目标平台为 Xilinx Artix-7（XC7A200T，Vivado 2019.2）。

目前可独立测试核心功能单元、寄存器堆和仿真存储子系统。流水级、CSR 和处理器顶层尚未集成，不能直接运行整机程序。

## 设计文档

- [文档导航](docs/README.md)：按模块查找设计说明、源码和测试。
- [处理器核心](docs/core/README.md)：译码、立即数生成、寄存器读写和执行单元。
- [仿真存储子系统](docs/memory/README.md)：双端口访存、交叉开关、SRAM 和串口。
- [地址空间映射](docs/architecture/memory-map.md)：默认地址、仿真容量和越界行为。

## 目录结构

```text
LA32cpu/
├── docs/             # 项目设计文档，模块路径对应 src/
├── references/       # 本地官方资料、芯片手册和初赛提交包（Git 忽略）
├── src/
│   ├── common/       # 架构常量与指令编码
│   ├── core/         # 寄存器堆、功能单元（fu）与流水级（stage）
│   ├── memory/       # 存储总线、交叉开关与仿真外设（sim）
│   └── Elaborate.scala  # SystemVerilog 导出入口
├── test/src/         # ChiselSim 测试
├── build.mill        # Scala、Chisel 与测试依赖
└── Makefile          # 常用构建命令
```

## 快速开始

### 运行单元测试

```bash
make test
# 或
mill -i test
```

### 导出 SystemVerilog（Vivado 2019.2 兼容）

```bash
mill -i runMain Elaborate --module ALU --target-dir build/verilog/ALU
mill -i runMain Elaborate --module Multiplier --target-dir build/verilog/Multiplier
mill -i runMain Elaborate --module Divider --target-dir build/verilog/Divider
mill -i runMain Elaborate --module BRU --target-dir build/verilog/BRU
mill -i runMain Elaborate --module Decoder --target-dir build/verilog/Decoder
mill -i runMain Elaborate --module ImmGen --target-dir build/verilog/ImmGen
mill -i runMain Elaborate --module RegFile --target-dir build/verilog/RegFile
mill -i runMain Elaborate --module RegFileNoReset --target-dir build/verilog/RegFileNoReset
mill -i runMain Elaborate --module RegFile4R2W --target-dir build/verilog/RegFile4R2W
mill -i runMain Elaborate --module MemCrossbar --target-dir build/verilog/MemCrossbar
```

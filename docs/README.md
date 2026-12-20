# LA32cpu 设计文档

[项目首页与构建方法](../README.md)

## 按问题查阅

| 想了解什么 | 从这里开始 |
| --- | --- |
| 一条指令如何确定操作数和执行单元？ | [处理器核心](core/README.md) |
| 取指和数据访存什么时候能并行？ | [仿真存储子系统](memory/README.md) |
| 程序应该装入哪里？哪些地址能访问串口？ | [地址空间映射](architecture/memory-map.md) |
| 位宽、寄存器数量和指令编码在哪里定义？ | [架构常量](../src/common/Consts.scala) · [指令编码](../src/common/Instructions.scala) |

## 文档约定

- `architecture/` 记录跨模块全局约定。
- 独立功能单元集合（如 `core/fu/`）由一份统一 [spec.md](core/fu/spec.md) 汇总接入契约，各单元保留独立微架构与综合设计页（如 [ALU.scala](../src/core/fu/ALU.scala) 对应 [ALU.md](core/fu/ALU.md)）。
- 强协作子系统（如 `memory/`、后续 `core/stage/`）以 `spec.md`（外部接口契约）与 `design.md`（微架构设计）双文档组织，由子系统 `README.md` 导航。
- 没有实现的模块暂不建空页；官方原始资料单独放在本地 `references/`。

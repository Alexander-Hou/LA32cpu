package common

import chisel3._

object Consts {
  // LA32 架构位宽，单位：bit
  val DATA_WIDTH = 32         // 处理器基本整数数据的位宽
  val INST_WIDTH = 32         // 指令编码的位宽
  val ADDR_WIDTH = 32         // 内存地址的位宽
  val PC_WIDTH   = ADDR_WIDTH // 保存当前指令地址所需的位宽

  // 通用寄存器：r0 ~ r31；r0 恒为零
  val GPR_COUNT      = 32
  val GPR_ADDR_WIDTH = 5
  val ZERO_REG_ADDR  = 0.U(GPR_ADDR_WIDTH.W)

  // 指令和字的长度，单位：byte
  val INST_BYTES = INST_WIDTH / 8
  val WORD_BYTES = DATA_WIDTH / 8

  // 复位后第一条指令的地址
  val START_ADDR = "h1c000000".U(PC_WIDTH.W)
}

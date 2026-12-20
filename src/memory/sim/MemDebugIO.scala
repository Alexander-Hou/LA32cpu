package memory.sim

import chisel3._
import common.Consts._

/*
  仿真测试后门调试口
  用于测试前灌入指令/数据以及测试后校验内存结果
 */
class MemDebugIO extends Bundle {
  val en     = Input(Bool())              // 后门使能（拉高时暂停正常访存接收）
  val wen    = Input(Bool())              // true: 写整字, false: 读整字
  val addr   = Input(UInt(ADDR_WIDTH.W))  // 32 位字节地址
  val wdata  = Input(UInt(DATA_WIDTH.W))  // 写入的 32 位整字
  val rvalid = Output(Bool())             // 读后门下一拍拉高，指示 rdata 有效
  val rdata  = Output(UInt(DATA_WIDTH.W)) // 读回的 32 位整字
}

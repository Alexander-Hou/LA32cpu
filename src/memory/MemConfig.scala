package memory

import chisel3._
import common.Consts._

// 地址空间定义
case class MemRegion(base: BigInt, size: BigInt) {
  def contains(addr: UInt): Bool = {
    val offset = addr - base.U(ADDR_WIDTH.W)
    (addr >= base.U(ADDR_WIDTH.W)) && (offset < size.U((ADDR_WIDTH + 1).W))
  }
}

// 龙芯杯仿真阶段内存系统参数配置
// 若官方体系结构规范微调了基址或串口地址，仅需修改此处默认值
case class SoCMemConfig(
  // 内存地址映射
  baseRamRegion: MemRegion = MemRegion(BigInt("80000000", 16), 4 * 1024 * 1024), // BaseRAM: 4MB
  extRamRegion:  MemRegion = MemRegion(BigInt("80400000", 16), 4 * 1024 * 1024), // ExtRAM:  4MB

  // URAT 地址
  uartDataAddr:    BigInt = BigInt("BFD003F8", 16), // 直连串口数据寄存器地址
  uartStatAddr:    BigInt = BigInt("BFD003FC", 16), // 直连串口状态寄存器地址
  simBaseRamBytes: Int = 64 * 1024,                 // 仿真期 BaseRAM 实际分配容量
  simExtRamBytes:  Int = 64 * 1024,                 // 仿真期 ExtRAM 实际分配容量

  // 读写延迟，单位为时钟周期
  baseRamReadLatency:  Int = 1, // BaseRAM 读延迟（拍数 >= 1）
  baseRamWriteLatency: Int = 1, // BaseRAM 写延迟（拍数 >= 1）
  extRamReadLatency:   Int = 1, // ExtRAM 读延迟（拍数 >= 1）
  extRamWriteLatency:  Int = 1, // ExtRAM 写延迟（拍数 >= 1）

  // URAT FIFO 深度
  uartFifoDepth: Int = 16) {
  require(simBaseRamBytes <= baseRamRegion.size)
  require(simExtRamBytes <= extRamRegion.size)
}

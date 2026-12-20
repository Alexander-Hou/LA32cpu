package memory.sim

import chisel3._
import chisel3.util._
import common.Consts._
import memory._

/*
  仿真阶段内存子系统顶层封装
  内部结构对齐龙芯杯个人赛远程实验板：
    imem / dmem -> MemCrossbar -> BaseRAM (MockSRAM) + ExtRAM (MockSRAM) + UART (MockUART)
  演进路径：
  1. 当前阶段：Core.imem/dmem 直接连 SimMemorySys，可通过 cfg 调节片外 SRAM 延迟拍数
  2. Cache 阶段：在 Core 与 SimMemorySys 之间插入 ICache / DCache，两端均为 MemMasterIO，零改动接入
  3. 上板阶段：复用 MemCrossbar，仅将 MockSRAM/MockUART 替换为片外异步 SRAM 与真实 UART 控制器
 */
class SimMemorySys(cfg: SoCMemConfig = SoCMemConfig()) extends Module {
  val io = IO(new Bundle {
    // 之前定义的 MemMasterIO 是站在 Master 的视角，这里需要反转
    val imem = Flipped(new MemMasterIO)
    val dmem = Flipped(new MemMasterIO)

    // 统一后门：按真实地址自动路由至 BaseRAM 或 ExtRAM
    val debug = new MemDebugIO

    // 模拟串口的接收和发送
    val uartRx = Flipped(Decoupled(UInt(8.W))) // 从外部接收一个字节
    val uartTx = Decoupled(UInt(8.W))          // 向外部发送一个字节
  })

  // 实例化交叉开关
  val crossbar = Module(new MemCrossbar(cfg))

  // 实例化两块 SRAM
  val baseRam = Module(
    new MockSRAM(
      baseAddr = cfg.baseRamRegion.base,
      sizeBytes = cfg.simBaseRamBytes,
      readLatency = cfg.baseRamReadLatency,
      writeLatency = cfg.baseRamWriteLatency
    )
  )
  val extRam  = Module(
    new MockSRAM(
      baseAddr = cfg.extRamRegion.base,
      sizeBytes = cfg.simExtRamBytes,
      readLatency = cfg.extRamReadLatency,
      writeLatency = cfg.extRamWriteLatency
    )
  )

  // 实例化 URAT
  val uart = Module(
    new MockUART(
      dataAddr = cfg.uartDataAddr,
      statAddr = cfg.uartStatAddr,
      fifoDepth = cfg.uartFifoDepth
    )
  )

  // 连接 CPU 侧接口
  crossbar.io.imem <> io.imem
  crossbar.io.dmem <> io.dmem

  // 连接 3 个从设备
  crossbar.io.baseRam <> baseRam.io.mem
  crossbar.io.extRam <> extRam.io.mem
  crossbar.io.uart <> uart.io.mem

  // 连接 URAT 的外部接口
  uart.io.rxIn <> io.uartRx
  io.uartTx <> uart.io.txOut

  // 统一 Debug 后门地址路由：根据真实地址落入 BaseRAM 还是 ExtRAM 自动分发
  val dbgHitBase = cfg.baseRamRegion.contains(io.debug.addr)
  val dbgHitExt  = cfg.extRamRegion.contains(io.debug.addr)

  baseRam.io.debug.en    := io.debug.en && dbgHitBase
  baseRam.io.debug.wen   := io.debug.wen
  baseRam.io.debug.addr  := io.debug.addr
  baseRam.io.debug.wdata := io.debug.wdata

  extRam.io.debug.en    := io.debug.en && dbgHitExt
  extRam.io.debug.wen   := io.debug.wen
  extRam.io.debug.addr  := io.debug.addr
  extRam.io.debug.wdata := io.debug.wdata

  val dbgReadValidReg = RegInit(false.B)
  val dbgSelBaseReg   = RegInit(false.B)
  val dbgSelExtReg    = RegInit(false.B)

  dbgReadValidReg := io.debug.en && !io.debug.wen
  dbgSelBaseReg   := dbgHitBase
  dbgSelExtReg    := dbgHitExt

  io.debug.rvalid := dbgReadValidReg
  io.debug.rdata  := Mux(
    dbgSelBaseReg,
    baseRam.io.debug.rdata,
    Mux(dbgSelExtReg, extRam.io.debug.rdata, 0.U(DATA_WIDTH.W))
  )
}

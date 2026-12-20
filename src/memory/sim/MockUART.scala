package memory.sim

import chisel3._
import chisel3.util._
import common.Consts._
import memory._

/*
  仿真串口外设（MMIO）：模拟龙芯杯直连串口的数据/状态寄存器交互
  状态寄存器位定义（沿用 ThinPad 常见布局，后续可按正式规范微调）：
  - bit[0]: TX Ready（1 表示发送队列未满，可写入新字节）
  - bit[1]: RX Data Ready（1 表示接收队列非空，有字节可读）
 */
class MockUART(
  dataAddr:  BigInt,
  statAddr:  BigInt,
  fifoDepth: Int = 16)
    extends Module {
  require(fifoDepth >= 1)

  val io = IO(new Bundle {
    val mem   = Flipped(new MemMasterIO)
    val rxIn  = Flipped(Decoupled(UInt(8.W))) // 测试平台向 CPU 发送字节的入口
    val txOut = Decoupled(UInt(8.W))          // CPU 向测试平台发出字节的出口
  })

  val rxQueue = Module(new Queue(UInt(8.W), fifoDepth))
  val txQueue = Module(new Queue(UInt(8.W), fifoDepth))

  rxQueue.io.enq <> io.rxIn
  io.txOut <> txQueue.io.deq

  // 默认不触发 FIFO 读写
  txQueue.io.enq.valid := false.B
  txQueue.io.enq.bits  := io.mem.req.bits.wdata(7, 0)
  rxQueue.io.deq.ready := false.B

  val respValidReg = RegInit(false.B)
  val respDataReg  = RegInit(0.U(DATA_WIDTH.W))

  val canAccept = !respValidReg || io.mem.resp.ready
  io.mem.req.ready       := canAccept
  io.mem.resp.valid      := respValidReg
  io.mem.resp.bits.rdata := respDataReg

  val req       = io.mem.req.bits
  val isDataReg = req.addr === dataAddr.U(ADDR_WIDTH.W)
  val isStatReg = req.addr === statAddr.U(ADDR_WIDTH.W)
  val statWord  = Cat(0.U((DATA_WIDTH - 2).W), rxQueue.io.deq.valid, txQueue.io.enq.ready)

  when(io.mem.req.fire) {
    respValidReg := true.B
    when(req.wr) {
      when(isDataReg && req.wstrb(0)) {
        txQueue.io.enq.valid := true.B
      }
      respDataReg := 0.U(DATA_WIDTH.W)
    }.otherwise {
      when(isDataReg) {
        rxQueue.io.deq.ready := true.B
        respDataReg          := Mux(rxQueue.io.deq.valid, Cat(0.U((DATA_WIDTH - 8).W), rxQueue.io.deq.bits), 0.U)
      }.elsewhen(isStatReg) {
        respDataReg := statWord
      }.otherwise {
        respDataReg := 0.U(DATA_WIDTH.W)
      }
    }
  }.elsewhen(io.mem.resp.fire) {
    respValidReg := false.B
  }
}

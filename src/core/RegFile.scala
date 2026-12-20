package core

import chisel3._
import common.Consts._

class RegReadPort extends Bundle {
  val addr = Input(UInt(GPR_ADDR_WIDTH.W))
  val data = Output(UInt(DATA_WIDTH.W))
}

class RegWritePort extends Bundle {
  val en   = Input(Bool())
  val addr = Input(UInt(GPR_ADDR_WIDTH.W))
  val data = Input(UInt(DATA_WIDTH.W))
}

// 2R1W 结构
class RegFileIO(readPorts: Int = 2, writePorts: Int = 1) extends Bundle {
  val read  = Vec(readPorts, new RegReadPort)
  val write = Vec(writePorts, new RegWritePort)
}

/*
  通用寄存器堆
  仅例化 r1 ~ r31，r0 硬连 0
  resetRegs 可按仿真/综合需求开或关
 */
class RegFile(
  readPorts:  Int = 2,
  writePorts: Int = 1,
  resetRegs:  Boolean = true)
    extends Module {
  val io = IO(new RegFileIO(readPorts, writePorts))

  val regs = Seq.tabulate(GPR_COUNT - 1) { i =>
    (if (resetRegs) RegInit(0.U(DATA_WIDTH.W)) else Reg(UInt(DATA_WIDTH.W))).suggestName(s"r${i + 1}")
  }

  /*
    构造完整的寄存器读取视图
    解决了将 r0 硬连接到 0 的问题
   */
  val regView = VecInit(0.U(DATA_WIDTH.W) +: regs)

  // 寄存器读取
  io.read.foreach(r => r.data := regView(r.addr))

  // 寄存器写入
  for {
    w <- io.write
    i <- 1 until GPR_COUNT
  } {
    when(w.en && w.addr === i.U) {
      regs(i - 1) := w.data
    }
  }
}

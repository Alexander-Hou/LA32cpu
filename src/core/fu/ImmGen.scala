package core.fu

import chisel3._
import chisel3.util._
import common.Consts._

object ImmType extends ChiselEnum {
  val NONE, UI5, SI12, UI12, SI14, OFFS16, SI20, OFFS26 = Value
}

class ImmGenInput extends Bundle {
  val inst    = UInt(INST_WIDTH.W)
  val immType = ImmType()
}

class ImmGenOutput extends Bundle {
  val imm = UInt(DATA_WIDTH.W)
}

class ImmGenIO extends Bundle {
  val in  = Input(new ImmGenInput)
  val out = Output(new ImmGenOutput)
}

class ImmGen extends Module {
  val io = IO(new ImmGenIO)

  val inst = io.in.inst

  val ui5    = Cat(0.U(27.W), inst(14, 10))
  val si12   = Cat(Fill(20, inst(21)), inst(21, 10))
  val ui12   = Cat(0.U(20.W), inst(21, 10))
  val si14   = Cat(Fill(16, inst(23)), inst(23, 10), 0.U(2.W))
  val offs16 = Cat(Fill(14, inst(25)), inst(25, 10), 0.U(2.W))
  val si20   = Cat(inst(24, 5), 0.U(12.W))
  val offs26 = Cat(Fill(4, inst(9)), inst(9, 0), inst(25, 10), 0.U(2.W))

  io.out.imm := MuxLookup(io.in.immType, 0.U(DATA_WIDTH.W))(
    Seq(
      ImmType.UI5    -> ui5,
      ImmType.SI12   -> si12,
      ImmType.UI12   -> ui12,
      ImmType.SI14   -> si14,
      ImmType.OFFS16 -> offs16,
      ImmType.SI20   -> si20,
      ImmType.OFFS26 -> offs26
    )
  )
}

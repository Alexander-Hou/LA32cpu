package core.fu

import chisel3._
import chisel3.util._
import common.Consts._

object ALUOp extends ChiselEnum {
  val ADD, SUB, SLT, SLTU, AND, OR, XOR, NOR, SLL, SRL, SRA, COPY_B = Value
}

class ALUInput extends Bundle {
  val src1 = UInt(DATA_WIDTH.W)
  val src2 = UInt(DATA_WIDTH.W)
  val op   = ALUOp()
}

class ALUOutput extends Bundle {
  val result = UInt(DATA_WIDTH.W)
}

class ALUIO extends Bundle {
  val in  = Input(new ALUInput)
  val out = Output(new ALUOutput)
}

class ALU extends Module {
  val io = IO(new ALUIO)

  val (src1, src2, op) = (io.in.src1, io.in.src2, io.in.op)

  // 共享加减法和比较逻辑
  val isSub    = op.isOneOf(ALUOp.SUB, ALUOp.SLT, ALUOp.SLTU)                               // 是否使用减法模式
  val sumExt   = Cat(0.U(1.W), src1, isSub) + Cat(0.U(1.W), Mux(isSub, ~src2, src2), isSub) // 使用一次加法完成加减法
  val adderRes = sumExt(DATA_WIDTH, 1)                                                      // 提取 32 位和/差
  val sltuBit  = ~sumExt(DATA_WIDTH + 1)                                                    // 无符号小于比较
  val sltBit   =
    Mux(src1(DATA_WIDTH - 1) === src2(DATA_WIDTH - 1), adderRes(DATA_WIDTH - 1), src1(DATA_WIDTH - 1)) // 有符号小于比较

  // 移位逻辑
  val shamt  = src2(4, 0)                         // 提取移位距离
  val shiftR =
    (Cat(op === ALUOp.SRA && src1(DATA_WIDTH - 1), src1).asSInt >> shamt).asUInt(DATA_WIDTH - 1, 0) // 共享逻辑右移和算术右移
  val shiftL = (src1 << shamt)(DATA_WIDTH - 1, 0) // 逻辑左移

  io.out.result := MuxLookup(op, 0.U(DATA_WIDTH.W))(
    Seq(
      ALUOp.ADD    -> adderRes,
      ALUOp.SUB    -> adderRes,
      ALUOp.SLT    -> sltBit,
      ALUOp.SLTU   -> sltuBit,
      ALUOp.AND    -> (src1 & src2),
      ALUOp.OR     -> (src1 | src2),
      ALUOp.XOR    -> (src1 ^ src2),
      ALUOp.NOR    -> ~(src1 | src2),
      ALUOp.SLL    -> shiftL,
      ALUOp.SRL    -> shiftR,
      ALUOp.SRA    -> shiftR,
      ALUOp.COPY_B -> src2
    )
  )
}

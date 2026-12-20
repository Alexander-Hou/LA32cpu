package core.fu

import chisel3._
import chisel3.util._
import common.Consts._

object MulOp extends ChiselEnum {
  val MUL, MULH, MULHU = Value
}

class MulInput extends Bundle {
  val src1 = UInt(DATA_WIDTH.W)
  val src2 = UInt(DATA_WIDTH.W)
  val op   = MulOp()
}

class MulOutput extends Bundle {
  val result = UInt(DATA_WIDTH.W)
}

class MulIO extends Bundle {
  val in    = Flipped(Decoupled(new MulInput))
  val out   = Decoupled(new MulOutput)
  val flush = Input(Bool())
}

// 三级流水线乘法器
class Multiplier extends Module {
  val io = IO(new MulIO)

  val (src1, src2, op) = (io.in.bits.src1, io.in.bits.src2, io.in.bits.op)

  // 三级流水线有效位
  val s1Valid = RegInit(false.B)
  val s2Valid = RegInit(false.B)
  val s3Valid = RegInit(false.B)

  /*
    可以按以下来理解：
    第三级存在有效结果，但是下游不能接收，此时流水线暂停
    即 val stall = s3Valid && !io.out.ready
    流水线全局写使能，如果没有发生阻塞，就允许流水线推进
    即 val pipeEn = !stall
   */
  val pipeEn = !s3Valid || io.out.ready // 回答的是内部流水线能不能向前推进
  io.in.ready := pipeEn && !io.flush // 回答上游模块：是否准备好接受新指令

  // 流水线有效位管理
  when(io.flush) {
    // 冲刷：取消所有在途乘法指令
    s1Valid := false.B
    s2Valid := false.B
    s3Valid := false.B
  }.elsewhen(pipeEn) {
    // 正常推进：有效位随数据向后传递
    s1Valid := io.in.valid
    s2Valid := s1Valid
    s3Valid := s2Valid
  }.otherwise {
    // 否则流水线暂停，所有有效位保持原值
    s1Valid := s1Valid
    s2Valid := s2Valid
    s3Valid := s3Valid
  }

  /*
    考虑 FPGA 的硬件资源限制：
    设计目标是 XC7A200T 上的 DSP48E1
    目标让综合工具能够按预期组合乘法资源
    这属于面向特定 FPGA 硬件结构的 RTL 优化
   */
  val (aH, aL) = (src1(31, 16), src1(15, 0))
  val (bH, bL) = (src2(31, 16), src2(15, 0))

  // 有符号乘积恒等式：
  // A_s*B_s = A_u*B_u - (a31*B_u + b31*A_u) * 2^32 (mod 2^64)
  val isSigned = op =/= MulOp.MULHU
  val isHigh   = op.isOneOf(MulOp.MULH, MulOp.MULHU)
  val signCorr =
    Mux(isSigned && src1(31), src2, 0.U(DATA_WIDTH.W)) +
      Mux(isSigned && src2(31), src1, 0.U(DATA_WIDTH.W))

  // Stage 1：4 路 16x16 无符号并行乘
  val s1PLL      = RegEnable(aL * bL, pipeEn)
  val s1PHL      = RegEnable(aH * bL, pipeEn)
  val s1PLH      = RegEnable(aL * bH, pipeEn)
  val s1PHH      = RegEnable(aH * bH, pipeEn)
  val s1SignCorr = RegEnable(signCorr, pipeEn)
  val s1IsHigh   = RegEnable(isHigh, pipeEn)

  // Stage 2：中项相加，同时把有符号修正项并入高 32 位
  val s2Mid    = RegEnable(s1PHL +& s1PLH, pipeEn)
  val s2Hi     = RegEnable(s1PHH - s1SignCorr, pipeEn)
  val s2Low    = RegEnable(s1PLL, pipeEn)
  val s2IsHigh = RegEnable(s1IsHigh, pipeEn)

  // Stage 3：高 48 位终加并按需选出高/低 32 位寄存输出（低 16 位无需参与加法）
  val prodHi48 = Cat(s2Hi, s2Low(31, 16)) + Cat(0.U(15.W), s2Mid)
  val prod64   = Cat(prodHi48, s2Low(15, 0))
  val s3Res    = RegEnable(Mux(s2IsHigh, prod64(63, 32), prod64(31, 0)), pipeEn)

  io.out.valid       := s3Valid && !io.flush
  io.out.bits.result := s3Res
}

package core.fu

import chisel3._
import chisel3.util._
import common.Consts._

object DivOp extends ChiselEnum {
  val DIV, MOD, DIVU, MODU = Value
}

class DivInput extends Bundle {
  val src1 = UInt(DATA_WIDTH.W)
  val src2 = UInt(DATA_WIDTH.W)
  val op   = DivOp()
}

class DivOutput extends Bundle {
  val result = UInt(DATA_WIDTH.W)
}

class DivIO extends Bundle {
  val in    = Flipped(Decoupled(new DivInput))
  val out   = Decoupled(new DivOutput)
  val flush = Input(Bool())
}

// Radix-4 + Early-Out 迭代除法器（拆拍确保每拍最多 1 条 CARRY4 进位链，适配 XC7A200T）
class Divider extends Module {
  val io = IO(new DivIO)

  val (src1, src2, op) = (io.in.bits.src1, io.in.bits.src2, io.in.bits.op)

  // 状态机的组织
  object State extends ChiselEnum {
    val sIdle, sAbs, sPrep, sCalc, sFix, sDone = Value
  } // 分别对应空闲态、取绝对值态、预处理态、计算态、修正态、完成态
  import State._

  val state = RegInit(sIdle)

  // 运算数据寄存器
  val aReg   = Reg(UInt(DATA_WIDTH.W))       // 保存被除数，最终会演变成保存商
  val dReg   = Reg(UInt(DATA_WIDTH.W))       // 保存除数
  val d3Reg  = Reg(UInt((DATA_WIDTH + 2).W)) // 保存三倍除数
  val rReg   = Reg(UInt(DATA_WIDTH.W))       // 保存余数
  val resReg = Reg(UInt(DATA_WIDTH.W))       // 保存最终结果

  // 运算控制寄存器
  val cntReg        = Reg(UInt(4.W)) // 迭代计数器
  val isUnsignedReg = Reg(Bool())    // 是否为无符号运算
  val isModReg      = Reg(Bool())    // 是否需要输出余数
  val qNegReg       = Reg(Bool())    // 商是否取负
  val rNegReg       = Reg(Bool())    // 余数是否取负

  io.in.ready        := (state === sIdle) && !io.flush
  io.out.valid       := (state === sDone) && !io.flush
  io.out.bits.result := resReg

  switch(state) {
    // 空闲状态，负责接收一条新的除法指令，并将它所需要的信息保存下来
    // 锁存原始输入，避免给 EXU 前递通路增加组合逻辑
    is(sIdle) {
      when(io.in.fire) {
        aReg          := src1
        dReg          := src2
        isUnsignedReg := op.isOneOf(DivOp.DIVU, DivOp.MODU)
        isModReg      := op.isOneOf(DivOp.MOD, DivOp.MODU)
        state         := sAbs
      }
    }

    // 不单独设有符号除法器，先将所有除法转换成无符号除法，计算后再恢复符号
    is(sAbs) {
      // 判断两个操作数是否为负数
      val aNeg = !isUnsignedReg && aReg(DATA_WIDTH - 1)
      val dNeg = !isUnsignedReg && dReg(DATA_WIDTH - 1)

      // 提前记录商和余数的符号
      qNegReg := aNeg ^ dNeg
      rNegReg := aNeg

      // 将操作数转换为绝对值
      aReg  := Mux(aNeg, -aReg, aReg)
      dReg  := Mux(dNeg, -dReg, dReg)
      state := sPrep
    }

    // 预处理与提前结束
    is(sPrep) {
      when(dReg === 0.U) {
        // 除数为零
        aReg    := "hffffffff".U(DATA_WIDTH.W)
        rReg    := aReg
        qNegReg := false.B // 禁止商的符号恢复
        state   := sFix
      }.elsewhen(aReg < dReg) {
        // 被除数小于除数
        aReg  := 0.U
        rReg  := aReg
        state := sFix
      }.otherwise {
        // 正常的除法运算
        // 实现以两个 bit 为粒度的前导零计数器
        val pairNonZero = VecInit(
          (0 until 16).map(i => aReg(2 * i + 1, 2 * i).orR)
        ) // 每组元素是否非零

        val skipPairs = PriorityEncoder(Reverse(pairNonZero.asUInt)) // 允许跳过的分组数量

        /*
          Radix-4 每一轮都可能需要减去：0D 1D 2D 3D
          0D 直接用常数 0，不需要提前计算
          1D 直接用 dReg，不需要提前计算
          2D 只需固定左移一位，导线拼接，不需要提前计算
          3D 用加法器实现，需要提前计算以缩短迭代路径
         */
        d3Reg := Cat(0.U(2.W), dReg) + Cat(0.U(1.W), dReg, 0.U(1.W))

        /*
          每组包含 2 bit，因此需要左移 skipPairs * 2 位
          跳过前导全零分组，将第一组非零数据对齐到 aReg[31:30]
         */
        aReg := (aReg << Cat(skipPairs, 0.U(1.W)))(DATA_WIDTH - 1, 0)

        // 初始化迭代过程
        rReg   := 0.U
        cntReg := 15.U - skipPairs
        state  := sCalc
      }
    }

    // Radix-4 迭代：每拍消耗 2 位被除数，产生 2 位商
    is(sCalc) {
      // 将上一轮余数左移 2 位，并移入被除数最高 2 位，得到 34 位临时余数
      val remNext = Cat(rReg, aReg(DATA_WIDTH - 1, DATA_WIDTH - 2))

      // 三个并行减法器，分别尝试减去 1D、2D、3D
      val sub1 = Cat(0.U(1.W), remNext) - Cat(0.U(3.W), dReg)
      val sub2 = Cat(0.U(1.W), remNext) - Cat(0.U(2.W), dReg, 0.U(1.W))
      val sub3 = Cat(0.U(1.W), remNext) - Cat(0.U(1.W), d3Reg)

      /*
        判断临时余数是否大于等于对应倍数的除数
        35位减法结果的最高位为0表示未发生借位，取反后表示试减成功
       */
      val (ge1, ge2, ge3) = (!sub1(DATA_WIDTH + 2), !sub2(DATA_WIDTH + 2), !sub3(DATA_WIDTH + 2))

      /*
        本轮产生的2位商
        优先选择能够成功减去的最大除数倍数
        优先级：3D > 2D > 1D > 0D
       */
      val qDigit = MuxCase(0.U(2.W), Seq(ge3 -> 3.U(2.W), ge2 -> 2.U(2.W), ge1 -> 1.U(2.W)))

      /*
        rNext：本轮计算得到的新余数
        按照与商数字相同的优先级选择对应试减结果
        如果均不能减，则直接保留临时余数
       */
      val rNext = MuxCase(
        remNext(DATA_WIDTH - 1, 0),
        Seq(ge3 -> sub3(DATA_WIDTH - 1, 0), ge2 -> sub2(DATA_WIDTH - 1, 0), ge1 -> sub1(DATA_WIDTH - 1, 0))
      )

      rReg := rNext                                // 更新余数寄存器
      aReg := Cat(aReg(DATA_WIDTH - 3, 0), qDigit) // 更新被除数-商寄存器

      // 判断是否结束迭代
      when(cntReg === 0.U) {
        state := sFix
      }.otherwise {
        cntReg := cntReg - 1.U
      }
    }

    // 符号恢复并锁存结果（余数与被除数同号）
    is(sFix) {
      val qFinal = Mux(qNegReg, -aReg, aReg)
      val rFinal = Mux(rNegReg, -rReg, rReg)
      resReg := Mux(isModReg, rFinal, qFinal)
      state  := sDone
    }

    // 保活输出直到下游握手完成
    is(sDone) {
      when(io.out.fire) {
        state := sIdle
      }
    }
  }

  when(io.flush) {
    state := sIdle
  }
}

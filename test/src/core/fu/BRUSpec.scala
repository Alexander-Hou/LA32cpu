package core.fu

import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class BRUSpec extends AnyFlatSpec with ChiselSim {

  def mask32(x: Long): Long = x & 0xffffffffL

  val allOps = Seq(
    BRUOp.BEQ,
    BRUOp.BNE,
    BRUOp.BLT,
    BRUOp.BGE,
    BRUOp.BLTU,
    BRUOp.BGEU,
    BRUOp.B,
    BRUOp.BL,
    BRUOp.JIRL
  )

  def refCheck(
    dut:        BRU,
    op:         BRUOp.Type,
    src1:       Long,
    src2:       Long,
    pc:         Long,
    imm:        Long,
    rs1Addr:    Int = 5,
    rdAddr:     Int = 0,
    predTaken:  Boolean = false,
    predTarget: Long = 0L
  ): Unit = {
    val a  = src1.toInt
    val b  = src2.toInt
    val ua = mask32(src1)
    val ub = mask32(src2)
    val up = mask32(pc)
    val ui = mask32(imm)
    val pt = mask32(predTarget)

    val expTaken      = op match {
      case BRUOp.BEQ  => ua == ub
      case BRUOp.BNE  => ua != ub
      case BRUOp.BLT  => a < b
      case BRUOp.BGE  => a >= b
      case BRUOp.BLTU => ua < ub
      case BRUOp.BGEU => ua >= ub
      case _          => true
    }
    val expTarget     = mask32((if (op == BRUOp.JIRL) ua else up) + ui)
    val expResult     = mask32(up + 4L)
    val expRedirect   = if (expTaken) expTarget else expResult
    val expMispredict = (expTaken != predTaken) || (expTaken && (expTarget != pt))
    val expType       = op match {
      case BRUOp.B    => BranchType.JUMP
      case BRUOp.BL   => BranchType.CALL
      case BRUOp.JIRL =>
        if (rdAddr == 1) BranchType.ICALL
        else if (rdAddr == 0 && rs1Addr == 1 && ui == 0L) BranchType.RET
        else BranchType.INDIRECT
      case _          => BranchType.COND
    }

    dut.io.in.op.poke(op)
    dut.io.in.src1.poke(ua.U)
    dut.io.in.src2.poke(ub.U)
    dut.io.in.pc.poke(up.U)
    dut.io.in.imm.poke(ui.U)
    dut.io.in.rs1Addr.poke(rs1Addr.U)
    dut.io.in.rdAddr.poke(rdAddr.U)
    dut.io.in.pred.taken.poke(predTaken.B)
    dut.io.in.pred.target.poke(pt.U)

    val ctx = s"op=$op src1=0x${ua.toHexString} src2=0x${ub.toHexString} pc=0x${up.toHexString} imm=0x${ui.toHexString}"
    dut.io.out.result.expect(expResult.U, s"$ctx result")
    dut.io.out.taken.expect(expTaken.B, s"$ctx taken")
    dut.io.out.target.expect(expTarget.U, s"$ctx target")
    dut.io.out.brType.expect(expType, s"$ctx brType")
    dut.io.out.mispredict.expect(expMispredict.B, s"$ctx mispredict")
    dut.io.out.redirectTarget.expect(expRedirect.U, s"$ctx redirectTarget")
  }

  behavior.of("BRU")

  it should "evaluate all 9 branch instructions accurately on corner cases" in {
    val corners = Seq(0x00000000L, 0x00000001L, 0x7fffffffL, 0x80000000L, 0xfffffffeL, 0xffffffffL)

    simulate(new BRU) { dut =>
      for {
        op <- allOps
        a  <- corners
        b  <- corners
      } {
        refCheck(dut, op, a, b, pc = 0x1c000100L, imm = 0xffffffe0L)
      }
    }
  }

  it should "classify all 6 BranchType cases and preserve unaligned JIRL target bits" in {
    simulate(new BRU) { dut =>
      // JIRL 目标保留低 2 位不清零（由 IFU 报 ADEF）
      refCheck(
        dut,
        BRUOp.JIRL,
        src1 = 0x1c000003L,
        src2 = 0L,
        pc = 0x1c000010L,
        imm = 0x00000004L,
        rs1Addr = 5,
        rdAddr = 0
      )
      refCheck(
        dut,
        BRUOp.JIRL,
        src1 = 0x1c000001L,
        src2 = 0L,
        pc = 0xfffffffcL,
        imm = 0x00000000L,
        rs1Addr = 5,
        rdAddr = 1
      )

      // JIRL ABI 细分边界：RET / ICALL / INDIRECT
      refCheck(dut, BRUOp.JIRL, src1 = 0x1c000200L, src2 = 0L, pc = 0x1c000100L, imm = 0L, rs1Addr = 1, rdAddr = 0)
      refCheck(dut, BRUOp.JIRL, src1 = 0x1c000200L, src2 = 0L, pc = 0x1c000100L, imm = 4L, rs1Addr = 1, rdAddr = 0)
      refCheck(dut, BRUOp.JIRL, src1 = 0x1c000200L, src2 = 0L, pc = 0x1c000100L, imm = 0L, rs1Addr = 1, rdAddr = 1)
      refCheck(dut, BRUOp.JIRL, src1 = 0x1c000200L, src2 = 0L, pc = 0x1c000100L, imm = 0L, rs1Addr = 1, rdAddr = 5)
      refCheck(dut, BRUOp.JIRL, src1 = 0x1c000200L, src2 = 0L, pc = 0x1c000100L, imm = 0L, rs1Addr = 7, rdAddr = 0)

      // B / BL / 条件分支类型
      refCheck(dut, BRUOp.B, src1 = 0L, src2 = 0L, pc = 0x1c000100L, imm = 0x00000040L)
      refCheck(dut, BRUOp.BL, src1 = 0L, src2 = 0L, pc = 0x1c000100L, imm = 0x00000040L, rdAddr = 1)
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 1L, pc = 0x1c000100L, imm = 0x00000010L)
    }
  }

  it should "detect all misprediction scenarios accurately" in {
    simulate(new BRU) { dut =>
      val pc     = 0x1c000100L
      val imm    = 0x00000020L
      val target = pc + imm

      // 1. 不跳且预测不跳（pred.target 为任意值也不应误报）
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 2L, pc, imm, predTaken = false, predTarget = 0xdeadbeefL)
      // 2. 实际跳但预测不跳 -> mispredict, redirect = target
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 1L, pc, imm, predTaken = false, predTarget = 0L)
      // 3. 实际不跳但预测跳（假跳）-> mispredict, redirect = pc + 4
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 2L, pc, imm, predTaken = true, predTarget = target)
      // 4. 实际跳且预测跳且目标正确 -> 命中
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 1L, pc, imm, predTaken = true, predTarget = target)
      // 5. 实际跳且预测跳但目标错误 -> mispredict, redirect = target
      refCheck(dut, BRUOp.BEQ, src1 = 1L, src2 = 1L, pc, imm, predTaken = true, predTarget = target + 4L)
    }
  }

  it should "match reference model on randomized vectors across all operations" in {
    val rng = new Random(2026)

    simulate(new BRU) { dut =>
      for {
        op <- allOps
        _  <- 0 until 200
      } {
        val a          = mask32(rng.nextInt().toLong)
        val b          = mask32(rng.nextInt().toLong)
        val pc         = mask32(rng.nextInt().toLong & ~3L)
        val imm        = if (rng.nextInt(5) == 0) 0L else mask32(rng.nextInt().toLong & ~3L)
        val rs1Addr    = if (rng.nextBoolean()) 1 else rng.nextInt(32)
        val rdAddr     = rng.nextInt(4)
        val predTaken  = rng.nextBoolean()
        val exactTgt   = mask32((if (op == BRUOp.JIRL) a else pc) + imm)
        val predTarget = if (rng.nextBoolean()) exactTgt else mask32(rng.nextInt().toLong)
        refCheck(dut, op, a, b, pc, imm, rs1Addr, rdAddr, predTaken, predTarget)
      }
    }
  }
}

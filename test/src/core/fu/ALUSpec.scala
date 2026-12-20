package core.fu

import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class ALUSpec extends AnyFlatSpec with ChiselSim {

  def mask32(x: Long): Long = x & 0xffffffffL

  def refALU(src1: Long, src2: Long, op: ALUOp.Type): Long = {
    val a  = src1.toInt
    val b  = src2.toInt
    val ua = mask32(src1)
    val ub = mask32(src2)
    val sh = (ub & 0x1fL).toInt

    op match {
      case ALUOp.ADD    => mask32(ua + ub)
      case ALUOp.SUB    => mask32(ua - ub)
      case ALUOp.SLT    => if (a < b) 1L else 0L
      case ALUOp.SLTU   => if (ua < ub) 1L else 0L
      case ALUOp.AND    => mask32(ua & ub)
      case ALUOp.OR     => mask32(ua | ub)
      case ALUOp.XOR    => mask32(ua ^ ub)
      case ALUOp.NOR    => mask32(~(ua | ub))
      case ALUOp.SLL    => mask32((a << sh).toLong)
      case ALUOp.SRL    => mask32((a >>> sh).toLong)
      case ALUOp.SRA    => mask32((a >> sh).toLong)
      case ALUOp.COPY_B => ub
    }
  }

  val allOps = Seq(
    ALUOp.ADD,
    ALUOp.SUB,
    ALUOp.SLT,
    ALUOp.SLTU,
    ALUOp.AND,
    ALUOp.OR,
    ALUOp.XOR,
    ALUOp.NOR,
    ALUOp.SLL,
    ALUOp.SRL,
    ALUOp.SRA,
    ALUOp.COPY_B
  )

  behavior.of("ALU")

  it should "compute all LA32R ALU operations accurately on corner cases" in {
    val corners = Seq(
      0x00000000L, 0x00000001L, 0x0000001fL, 0x00000020L, 0x12345678L, 0x7fffffffL, 0x80000000L, 0x80000001L,
      0xfffffffeL, 0xffffffffL
    )

    simulate(new ALU) { dut =>
      for {
        op <- allOps
        a  <- corners
        b  <- corners
      } {
        dut.io.in.src1.poke(a.U)
        dut.io.in.src2.poke(b.U)
        dut.io.in.op.poke(op)
        dut.io.out.result.expect(refALU(a, b, op).U, s"op=$op a=0x${a.toHexString} b=0x${b.toHexString}")
      }
    }
  }

  it should "match reference model on randomized vectors across all operations" in {
    val rng = new Random(2026)

    simulate(new ALU) { dut =>
      for (op <- allOps) {
        for (_ <- 0 until 200) {
          val a = mask32(rng.nextInt().toLong)
          val b = mask32(rng.nextInt().toLong)
          dut.io.in.src1.poke(a.U)
          dut.io.in.src2.poke(b.U)
          dut.io.in.op.poke(op)
          dut.io.out.result.expect(refALU(a, b, op).U, s"op=$op a=0x${a.toHexString} b=0x${b.toHexString}")
        }
      }
    }
  }
}

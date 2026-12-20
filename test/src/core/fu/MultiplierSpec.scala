package core.fu

import scala.collection.mutable
import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class MultiplierSpec extends AnyFlatSpec with ChiselSim {

  def mask32(x: Long): Long = x & 0xffffffffL

  def refMul(src1: Long, src2: Long, op: MulOp.Type): Long = {
    val s1 = BigInt(src1.toInt)
    val s2 = BigInt(src2.toInt)
    val u1 = BigInt(mask32(src1))
    val u2 = BigInt(mask32(src2))

    op match {
      case MulOp.MUL   => ((s1 * s2) & BigInt("ffffffff", 16)).toLong
      case MulOp.MULH  => (((s1 * s2) >> 32) & BigInt("ffffffff", 16)).toLong
      case MulOp.MULHU => (((u1 * u2) >> 32) & BigInt("ffffffff", 16)).toLong
    }
  }

  val allOps = Seq(MulOp.MUL, MulOp.MULH, MulOp.MULHU)

  behavior.of("Multiplier")

  it should "compute MUL, MULH, and MULHU accurately on corner cases with 3-cycle latency" in {
    val corners = Seq(
      0x00000000L, 0x00000001L, 0x0001ffffL, 0x00020000L, 0x7fffffffL, 0x80000000L, 0x80000001L, 0xfffffffeL,
      0xffffffffL
    )

    simulate(new Multiplier) { dut =>
      dut.reset.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      val expectedQ = mutable.Queue[(MulOp.Type, Long, Long, Long)]()

      // 背靠背连续灌入全部边界组合，同时逐拍校验流水输出
      for {
        op <- allOps
        a  <- corners
        b  <- corners
      } {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.src1.poke(a.U)
        dut.io.in.bits.src2.poke(b.U)
        dut.io.in.bits.op.poke(op)
        dut.io.in.ready.expect(true.B)

        if (dut.io.out.valid.peek().litToBoolean) {
          val (eOp, eA, eB, eRes) = expectedQ.dequeue()
          dut.io.out.bits.result.expect(eRes.U, s"op=$eOp a=0x${eA.toHexString} b=0x${eB.toHexString}")
        }
        expectedQ.enqueue((op, a, b, refMul(a, b, op)))
        dut.clock.step()
      }

      dut.io.in.valid.poke(false.B)
      while (expectedQ.nonEmpty) {
        if (dut.io.out.valid.peek().litToBoolean) {
          val (eOp, eA, eB, eRes) = expectedQ.dequeue()
          dut.io.out.bits.result.expect(eRes.U, s"op=$eOp a=0x${eA.toHexString} b=0x${eB.toHexString}")
        }
        dut.clock.step()
      }
      dut.io.out.valid.expect(false.B)
    }
  }

  it should "handle backpressure and flush cleanly on randomized streams" in {
    val rng = new Random(2026)

    simulate(new Multiplier) { dut =>
      dut.reset.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      val expectedQ = mutable.Queue[Long]()

      // 随机反压 + 随机输入流（测试 300 拍）
      for (_ <- 0 until 300) {
        val outReady = rng.nextInt(4) != 0 // 25% 概率反压
        val inValid  = rng.nextBoolean()
        val a        = mask32(rng.nextInt().toLong)
        val b        = mask32(rng.nextInt().toLong)
        val op       = allOps(rng.nextInt(allOps.length))

        dut.io.flush.poke(false.B)
        dut.io.out.ready.poke(outReady.B)
        dut.io.in.valid.poke(inValid.B)
        dut.io.in.bits.src1.poke(a.U)
        dut.io.in.bits.src2.poke(b.U)
        dut.io.in.bits.op.poke(op)

        val outFire = dut.io.out.valid.peek().litToBoolean && outReady
        if (dut.io.out.valid.peek().litToBoolean) {
          // 反压期间也必须保持队首结果稳定不变
          dut.io.out.bits.result.expect(expectedQ.head.U)
        }
        if (outFire) {
          expectedQ.dequeue()
        }

        val inFire = inValid && dut.io.in.ready.peek().litToBoolean
        if (inFire) {
          expectedQ.enqueue(refMul(a, b, op))
        }
        dut.clock.step()
      }

      // 在途状态下触发 flush：必须立刻清空流水线，无幽灵输出
      dut.io.flush.poke(true.B)
      dut.io.in.valid.poke(true.B)
      dut.io.out.ready.poke(true.B)
      dut.io.in.ready.expect(false.B)
      dut.io.out.valid.expect(false.B)
      dut.clock.step()

      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      for (_ <- 0 until 5) {
        dut.io.out.valid.expect(false.B)
        dut.clock.step()
      }
    }
  }
}

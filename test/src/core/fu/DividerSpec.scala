package core.fu

import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class DividerSpec extends AnyFlatSpec with ChiselSim {

  def mask32(x: Long): Long = x & 0xffffffffL

  def refDiv(src1: Long, src2: Long, op: DivOp.Type): Long = {
    val s1 = BigInt(src1.toInt)
    val s2 = BigInt(src2.toInt)
    val u1 = BigInt(mask32(src1))
    val u2 = BigInt(mask32(src2))

    op match {
      case DivOp.DIV  => ((s1 / s2) & BigInt("ffffffff", 16)).toLong
      case DivOp.MOD  => ((s1 % s2) & BigInt("ffffffff", 16)).toLong
      case DivOp.DIVU => ((u1 / u2) & BigInt("ffffffff", 16)).toLong
      case DivOp.MODU => ((u1 % u2) & BigInt("ffffffff", 16)).toLong
    }
  }

  def runSingle(dut: Divider, a: Long, b: Long, op: DivOp.Type, stallCycles: Int = 0): (Long, Int) = {
    dut.io.flush.poke(false.B)
    dut.io.out.ready.poke(false.B)
    dut.io.in.valid.poke(true.B)
    dut.io.in.bits.src1.poke(a.U)
    dut.io.in.bits.src2.poke(b.U)
    dut.io.in.bits.op.poke(op)
    dut.io.in.ready.expect(true.B)
    dut.clock.step()

    dut.io.in.valid.poke(false.B)

    var cycles = 0
    while (!dut.io.out.valid.peek().litToBoolean) {
      assert(cycles < 25, s"Divider timeout on op=$op a=0x${a.toHexString} b=0x${b.toHexString}")
      dut.clock.step()
      cycles += 1
    }

    val res = dut.io.out.bits.result.peek().litValue.toLong
    // 反压保活校验：out.ready 为低期间结果与 valid 必须保持稳定
    for (_ <- 0 until stallCycles) {
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.result.expect(res.U)
      dut.clock.step()
    }

    dut.io.out.ready.poke(true.B)
    dut.clock.step()
    dut.io.out.ready.poke(false.B)
    (res, cycles)
  }

  val allOps = Seq(DivOp.DIV, DivOp.MOD, DivOp.DIVU, DivOp.MODU)

  behavior.of("Divider")

  it should "compute DIV/MOD/DIVU/MODU accurately on all corner cases and speed up via Early-Out" in {
    val cases = Seq(
      // 4 象限符号测试（余数与被除数同号）
      (7L, 2L),
      (mask32(-7L), 2L),
      (7L, mask32(-2L)),
      (mask32(-7L), mask32(-2L)),
      // 最小负数除以 -1 溢出边界
      (0x80000000L, 0xffffffffL),
      (0x80000000L, 0x00000001L),
      (0x80000000L, 0x80000000L),
      (0x7fffffffL, 0xffffffffL),
      (0xffffffffL, 0x00000002L),
      (0xffffffffL, 0xffffffffL),
      // 零被除数与小数除大数快捷路径
      (0x00000000L, 0x00000007L),
      (0x00000000L, 0xffffffffL),
      (0x00000003L, 0x00000064L),
      // 典型小整数（触发 Early-Out）
      (1000L, 10L),
      (12345L, 67L)
    )

    simulate(new Divider) { dut =>
      dut.reset.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      for {
        op     <- allOps
        (a, b) <- cases
      } {
        val (res, cycles) = runSingle(dut, a, b, op, stallCycles = 2)
        val exp           = refDiv(a, b, op)
        assert(res == exp, f"Mismatch op=$op a=0x$a%08x b=0x$b%08x got=0x$res%08x exp=0x$exp%08x")

        // 验证快捷路径与 Early-Out 拍数收益
        if (a == 1000L && b == 10L) {
          assert(cycles <= 9, s"Expected Early-Out <= 9 cycles for 1000/10, got $cycles")
        }
        if (a == 3L && b == 100L) {
          assert(cycles <= 4, s"Expected fast path <= 4 cycles for 3/100, got $cycles")
        }
      }

      // 除零测试：不可死锁，必须正常结束握手
      for (op <- allOps) {
        val (_, cycles) = runSingle(dut, 0x12345678L, 0L, op)
        assert(cycles <= 4, s"Divide by zero should exit cleanly, took $cycles cycles")
      }
    }
  }

  it should "cancel in-flight division immediately on flush and accept a new request cleanly" in {
    simulate(new Divider) { dut =>
      dut.reset.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      // 在不同迭代拍数拉高 flush（覆盖 sAbs / sPrep / sCalc / sFix / sDone）
      for (flushAfter <- Seq(1, 2, 5, 10, 18, 19)) {
        dut.io.flush.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.src1.poke("h87654321".U)
        dut.io.in.bits.src2.poke("h00000013".U)
        dut.io.in.bits.op.poke(DivOp.DIVU)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)

        dut.clock.step(flushAfter)
        dut.io.flush.poke(true.B)
        dut.io.in.ready.expect(false.B)
        dut.io.out.valid.expect(false.B)
        dut.clock.step()
        dut.io.flush.poke(false.B)

        // 冲刷后立即回到空闲态，且紧跟的新除法结果完全准确
        dut.io.in.ready.expect(true.B)
        val (res, _) = runSingle(dut, 98765L, 43L, DivOp.MOD)
        assert(res == refDiv(98765L, 43L, DivOp.MOD))
      }
    }
  }

  it should "match reference model on randomized 32-bit and small-integer vectors" in {
    val rng = new Random(2026)

    simulate(new Divider) { dut =>
      dut.reset.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      for (op <- allOps) {
        for (i <- 0 until 80) {
          val a    =
            if (i % 2 == 0) mask32(rng.nextInt().toLong)
            else mask32((rng.nextInt(1 << 16) - (1 << 15)).toLong)
          val rawB =
            if (i % 3 == 0) mask32(rng.nextInt().toLong)
            else mask32((rng.nextInt(1000) - 500).toLong)
          val b    = if (rawB == 0L) 1L else rawB

          val (res, _) = runSingle(dut, a, b, op)
          val exp      = refDiv(a, b, op)
          assert(res == exp, f"Random mismatch op=$op a=0x$a%08x b=0x$b%08x got=0x$res%08x exp=0x$exp%08x")
        }
      }
    }
  }
}

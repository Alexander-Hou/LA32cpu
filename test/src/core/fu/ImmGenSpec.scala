package core.fu

import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class ImmGenSpec extends AnyFlatSpec with ChiselSim {

  def mask32(x: Long): Long = x & 0xffffffffL

  def signExtend(value: Long, bits: Int): Long = {
    val shift = 64 - bits
    mask32((value << shift) >> shift)
  }

  def refImmGen(inst: Long, immType: ImmType.Type): Long = immType match {
    case ImmType.NONE   => 0L
    case ImmType.UI5    => (inst >>> 10) & 0x1fL
    case ImmType.SI12   => signExtend((inst >>> 10) & 0xfffL, 12)
    case ImmType.UI12   => (inst >>> 10) & 0xfffL
    case ImmType.SI14   => signExtend(((inst >>> 10) & 0x3fffL) << 2, 16)
    case ImmType.OFFS16 => signExtend(((inst >>> 10) & 0xffffL) << 2, 18)
    case ImmType.SI20   => mask32(((inst >>> 5) & 0xfffffL) << 12)
    case ImmType.OFFS26 =>
      val lo16   = (inst >>> 10) & 0xffffL
      val hi10   = inst & 0x3ffL
      val offs26 = (hi10 << 16) | lo16
      signExtend(offs26 << 2, 28)
  }

  val allTypes = Seq(
    ImmType.NONE,
    ImmType.UI5,
    ImmType.SI12,
    ImmType.UI12,
    ImmType.SI14,
    ImmType.OFFS16,
    ImmType.SI20,
    ImmType.OFFS26
  )

  behavior.of("ImmGen")

  it should "generate all 7 LA32R immediate formats accurately on boundary cases" in {
    val cases = Seq(
      // NONE
      (ImmType.NONE, 0xffffffffL, 0x00000000L),
      // UI5: inst[14:10]
      (ImmType.UI5, 0x00408000L | (0x1fL << 10), 0x0000001fL),
      (ImmType.UI5, 0x00408000L | (0x00L << 10), 0x00000000L),
      // SI12: 正最大 0x7ff (+2047)、负最小 0x800 (-2048)、全 1 (-1)
      (ImmType.SI12, 0x02800000L | (0x7ffL << 10), 0x000007ffL),
      (ImmType.SI12, 0x02800000L | (0x800L << 10), 0xfffff800L),
      (ImmType.SI12, 0x02800000L | (0xfffL << 10), 0xffffffffL),
      // UI12: 最高位为 1 时必须零扩展
      (ImmType.UI12, 0x03800000L | (0x800L << 10), 0x00000800L),
      (ImmType.UI12, 0x03800000L | (0xfffL << 10), 0x00000fffL),
      // SI14: 左移 2 位后符号扩展
      (ImmType.SI14, 0x20000000L | (0x1fffL << 10), 0x00007ffcL),
      (ImmType.SI14, 0x20000000L | (0x2000L << 10), 0xffff8000L),
      (ImmType.SI14, 0x20000000L | (0x3fffL << 10), 0xfffffffcL),
      // OFFS16: 左移 2 位后符号扩展
      (ImmType.OFFS16, 0x58000000L | (0x7fffL << 10), 0x0001fffcL),
      (ImmType.OFFS16, 0x58000000L | (0x8000L << 10), 0xfffe0000L),
      (ImmType.OFFS16, 0x58000000L | (0xffffL << 10), 0xfffffffcL),
      // SI20: inst[24:5] << 12
      (ImmType.SI20, 0x14000000L | (0x12345L << 5), 0x12345000L),
      (ImmType.SI20, 0x14000000L | (0xfffffL << 5), 0xfffff000L),
      // OFFS26: 高 10 位在 inst[9:0]，低 16 位在 inst[25:10]，左移 2 位后符号扩展
      (ImmType.OFFS26, 0x50000000L | (0xffffL << 10) | 0x1ffL, 0x07fffffcL), // 最大正偏移
      (ImmType.OFFS26, 0x50000000L | (0x0000L << 10) | 0x200L, 0xf8000000L), // 最小负偏移（符号位在 inst[9]）
      (ImmType.OFFS26, 0x50000000L | (0xffffL << 10) | 0x3ffL, 0xfffffffcL), // -4
      (ImmType.OFFS26, 0x50000000L | (0x8000L << 10) | 0x000L, 0x00020000L)  // inst[25]=1 但 inst[9]=0 必须为正数
    )

    simulate(new ImmGen) { dut =>
      for ((immType, inst, expected) <- cases) {
        dut.io.in.inst.poke(inst.U(32.W))
        dut.io.in.immType.poke(immType)
        dut.io.out.imm.expect(expected.U(32.W), s"immType=$immType inst=0x${inst.toHexString}")
      }
    }
  }

  it should "match reference model on randomized instructions across all ImmTypes" in {
    val rng = new Random(2026)

    simulate(new ImmGen) { dut =>
      for {
        immType <- allTypes
        _       <- 0 until 200
      } {
        val inst = mask32(rng.nextInt().toLong)
        dut.io.in.inst.poke(inst.U(32.W))
        dut.io.in.immType.poke(immType)
        dut.io.out.imm.expect(refImmGen(inst, immType).U(32.W), s"immType=$immType inst=0x${inst.toHexString}")
      }
    }
  }
}

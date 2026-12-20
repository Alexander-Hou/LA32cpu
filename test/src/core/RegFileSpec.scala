package core

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class RegFileSpec extends AnyFlatSpec with ChiselSim {

  behavior.of("RegFile")

  it should "reset to zero, keep r0 hardwired to zero, and support 2R1W operations" in {
    simulate(new RegFile) { dut =>
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      // 复位后所有寄存器均为 0
      for (i <- 0 until 32) {
        dut.io.read(0).addr.poke(i.U)
        dut.io.read(1).addr.poke((31 - i).U)
        dut.io.read(0).data.expect(0.U)
        dut.io.read(1).data.expect(0.U)
      }

      // 尝试写入 r0 必须被忽略
      dut.io.write(0).en.poke(true.B)
      dut.io.write(0).addr.poke(0.U)
      dut.io.write(0).data.poke("hdeadbeef".U)
      dut.clock.step()

      dut.io.read(0).addr.poke(0.U)
      dut.io.read(0).data.expect(0.U)

      // 写入 r1 ~ r31 并读回验证
      for (i <- 1 until 32) {
        val value = (0x10000000L + i * 0x1111L).U
        dut.io.write(0).en.poke(true.B)
        dut.io.write(0).addr.poke(i.U)
        dut.io.write(0).data.poke(value)
        dut.clock.step()
      }

      // 写使能拉低后不可修改寄存器内容
      dut.io.write(0).en.poke(false.B)
      dut.io.write(0).addr.poke(5.U)
      dut.io.write(0).data.poke("h12345678".U)
      dut.clock.step()

      for (i <- 1 until 32) {
        val expected = (0x10000000L + i * 0x1111L).U
        dut.io.read(0).addr.poke(i.U)
        dut.io.read(1).addr.poke(0.U)
        dut.io.read(0).data.expect(expected)
        dut.io.read(1).data.expect(0.U)
      }
    }
  }

  it should "support parameterized 4R2W mode with later-port write priority" in {
    simulate(new RegFile(readPorts = 4, writePorts = 2)) { dut =>
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      // 两个写口同时写不同寄存器
      dut.io.write(0).en.poke(true.B)
      dut.io.write(0).addr.poke(1.U)
      dut.io.write(0).data.poke("h11112222".U)
      dut.io.write(1).en.poke(true.B)
      dut.io.write(1).addr.poke(2.U)
      dut.io.write(1).data.poke("h33334444".U)
      dut.clock.step()

      // 两个写口同时写同一寄存器 r3：后序写口 write(1) 优先
      dut.io.write(0).addr.poke(3.U)
      dut.io.write(0).data.poke("haaaaaaaa".U)
      dut.io.write(1).addr.poke(3.U)
      dut.io.write(1).data.poke("hbbbbbbbb".U)
      dut.clock.step()

      dut.io.write(0).en.poke(false.B)
      dut.io.write(1).en.poke(false.B)

      dut.io.read(0).addr.poke(0.U)
      dut.io.read(1).addr.poke(1.U)
      dut.io.read(2).addr.poke(2.U)
      dut.io.read(3).addr.poke(3.U)
      dut.io.read(0).data.expect(0.U)
      dut.io.read(1).data.expect("h11112222".U)
      dut.io.read(2).data.expect("h33334444".U)
      dut.io.read(3).data.expect("hbbbbbbbb".U)
    }
  }

  it should "keep r0 hardwired to zero and support normal writes when resetRegs is false" in {
    simulate(new RegFile(readPorts = 2, writePorts = 1, resetRegs = false)) { dut =>
      // 无复位模式下，r0 仍必须恒为 0 且不可被写入
      dut.io.write(0).en.poke(true.B)
      dut.io.write(0).addr.poke(0.U)
      dut.io.write(0).data.poke("hdeadbeef".U)
      dut.clock.step()

      dut.io.read(0).addr.poke(0.U)
      dut.io.read(0).data.expect(0.U)

      // 写入 r1 与 r31 并验证读回
      dut.io.write(0).addr.poke(1.U)
      dut.io.write(0).data.poke("h12345678".U)
      dut.clock.step()

      dut.io.write(0).addr.poke(31.U)
      dut.io.write(0).data.poke("h87654321".U)
      dut.clock.step()

      dut.io.write(0).en.poke(false.B)
      dut.io.read(0).addr.poke(1.U)
      dut.io.read(1).addr.poke(31.U)
      dut.io.read(0).data.expect("h12345678".U)
      dut.io.read(1).data.expect("h87654321".U)
    }
  }
}

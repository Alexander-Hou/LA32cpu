package memory

import scala.util.Random

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import memory.sim._
import org.scalatest.flatspec.AnyFlatSpec

class SimMemorySpec extends AnyFlatSpec with ChiselSim {

  private val BaseRamBase = 0x80000000L
  private val ExtRamBase  = 0x80400000L
  private val UartData    = 0xbfd003f8L
  private val UartStat    = 0xbfd003fcL

  private def smallCfg(
    baseRdLat: Int = 1,
    baseWrLat: Int = 1,
    extRdLat:  Int = 1,
    extWrLat:  Int = 1
  ): SoCMemConfig = SoCMemConfig(
    simBaseRamBytes = 4096,
    simExtRamBytes = 4096,
    baseRamReadLatency = baseRdLat,
    baseRamWriteLatency = baseWrLat,
    extRamReadLatency = extRdLat,
    extRamWriteLatency = extWrLat
  )

  private def resetDut(dut: SimMemorySys): Unit = {
    dut.reset.poke(true.B)

    dut.io.imem.req.valid.poke(false.B)
    dut.io.imem.req.bits.wr.poke(false.B)
    dut.io.imem.req.bits.addr.poke(BaseRamBase.U)
    dut.io.imem.req.bits.wstrb.poke(0.U)
    dut.io.imem.req.bits.wdata.poke(0.U)
    dut.io.imem.resp.ready.poke(true.B)

    dut.io.dmem.req.valid.poke(false.B)
    dut.io.dmem.req.bits.wr.poke(false.B)
    dut.io.dmem.req.bits.addr.poke(ExtRamBase.U)
    dut.io.dmem.req.bits.wstrb.poke(0.U)
    dut.io.dmem.req.bits.wdata.poke(0.U)
    dut.io.dmem.resp.ready.poke(true.B)

    dut.io.debug.en.poke(false.B)
    dut.io.debug.wen.poke(false.B)
    dut.io.debug.addr.poke(BaseRamBase.U)
    dut.io.debug.wdata.poke(0.U)

    dut.io.uartRx.valid.poke(false.B)
    dut.io.uartRx.bits.poke(0.U)
    dut.io.uartTx.ready.poke(false.B)

    dut.clock.step()
    dut.reset.poke(false.B)
  }

  private def debugWriteWord(dut: SimMemorySys, addr: Long, data: Long): Unit = {
    dut.io.debug.en.poke(true.B)
    dut.io.debug.wen.poke(true.B)
    dut.io.debug.addr.poke(addr.U)
    dut.io.debug.wdata.poke((data & 0xffffffffL).U)
    dut.clock.step()
    dut.io.debug.en.poke(false.B)
    dut.io.debug.wen.poke(false.B)
  }

  private def debugReadWord(dut: SimMemorySys, addr: Long): Long = {
    dut.io.debug.en.poke(true.B)
    dut.io.debug.wen.poke(false.B)
    dut.io.debug.addr.poke(addr.U)
    dut.clock.step()
    dut.io.debug.en.poke(false.B)
    dut.io.debug.rvalid.expect(true.B)
    dut.io.debug.rdata.peek().litValue.toLong
  }

  // 便捷加载函数：可将小端序原始字节流（如 make -C asm 生成的 .bin）直接写入 BaseRAM / ExtRAM
  private def loadBytesLittleEndian(dut: SimMemorySys, startAddr: Long, bytes: Array[Byte]): Unit = {
    val paddedLen = ((bytes.length + 3) / 4) * 4
    var i         = 0
    while (i < paddedLen) {
      val b0   = if (i + 0 < bytes.length) bytes(i + 0) & 0xffL else 0L
      val b1   = if (i + 1 < bytes.length) bytes(i + 1) & 0xffL else 0L
      val b2   = if (i + 2 < bytes.length) bytes(i + 2) & 0xffL else 0L
      val b3   = if (i + 3 < bytes.length) bytes(i + 3) & 0xffL else 0L
      val word = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24)
      debugWriteWord(dut, startAddr + i.toLong, word)
      i += 4
    }
  }

  behavior.of("SimMemorySys")

  it should "run imem on BaseRAM and dmem on ExtRAM in parallel at full 1-op/cycle throughput" in {
    simulate(new SimMemorySys(smallCfg())) { dut =>
      resetDut(dut)

      val insts = Seq(0x0280040cL, 0x2880018dL, 0x2980118dL, 0x4c000020L)
      val datas = Seq(0x11223344L, 0x55667788L, 0x99aabbccL, 0xddeeff00L)
      for (i <- insts.indices) {
        debugWriteWord(dut, BaseRamBase + i * 4L, insts(i))
        debugWriteWord(dut, ExtRamBase + i * 4L, datas(i))
      }

      // 背靠背并行：imem 读 BaseRAM，dmem 读 ExtRAM，两路零冲突满吞吐
      for (i <- insts.indices) {
        dut.io.imem.req.valid.poke(true.B)
        dut.io.imem.req.bits.wr.poke(false.B)
        dut.io.imem.req.bits.addr.poke((BaseRamBase + i * 4L).U)
        dut.io.imem.req.ready.expect(true.B)

        dut.io.dmem.req.valid.poke(true.B)
        dut.io.dmem.req.bits.wr.poke(false.B)
        dut.io.dmem.req.bits.addr.poke((ExtRamBase + i * 4L).U)
        dut.io.dmem.req.ready.expect(true.B)

        if (i == 0) {
          dut.io.imem.resp.valid.expect(false.B)
          dut.io.dmem.resp.valid.expect(false.B)
        } else {
          dut.io.imem.resp.valid.expect(true.B)
          dut.io.imem.resp.bits.rdata.expect(insts(i - 1).U)
          dut.io.dmem.resp.valid.expect(true.B)
          dut.io.dmem.resp.bits.rdata.expect(datas(i - 1).U)
        }
        dut.clock.step()
      }

      dut.io.imem.req.valid.poke(false.B)
      dut.io.dmem.req.valid.poke(false.B)
      dut.io.imem.resp.valid.expect(true.B)
      dut.io.imem.resp.bits.rdata.expect(insts.last.U)
      dut.io.dmem.resp.valid.expect(true.B)
      dut.io.dmem.resp.bits.rdata.expect(datas.last.U)

      dut.clock.step()
      dut.io.imem.resp.valid.expect(false.B)
      dut.io.dmem.resp.valid.expect(false.B)
    }
  }

  it should "prioritize dmem over imem when both access BaseRAM simultaneously (monitor self-modifying code flow)" in {
    simulate(new SimMemorySys(smallCfg())) { dut =>
      resetDut(dut)

      val monInstAddr = BaseRamBase + 0x0000L
      val usrInstAddr = BaseRamBase + 0x0400L
      val monInst     = 0x00100000L
      val newUsrInst  = 0x1400000cL

      debugWriteWord(dut, monInstAddr, monInst)

      // 周期 0：监控程序一边从 BaseRAM 取指，一边通过 dmem 向 BaseRAM 写入用户程序指令
      dut.io.imem.req.valid.poke(true.B)
      dut.io.imem.req.bits.wr.poke(false.B)
      dut.io.imem.req.bits.addr.poke(monInstAddr.U)

      dut.io.dmem.req.valid.poke(true.B)
      dut.io.dmem.req.bits.wr.poke(true.B)
      dut.io.dmem.req.bits.addr.poke(usrInstAddr.U)
      dut.io.dmem.req.bits.wstrb.poke("b1111".U)
      dut.io.dmem.req.bits.wdata.poke(newUsrInst.U)

      // 冲突仲裁：dmem 优先通过，imem 暂停等待
      dut.io.dmem.req.ready.expect(true.B)
      dut.io.imem.req.ready.expect(false.B)
      dut.clock.step()

      // 周期 1：dmem 写完成返回；撤下 dmem 请求后，imem 立刻被 BaseRAM 接收
      dut.io.dmem.req.valid.poke(false.B)
      dut.io.dmem.resp.valid.expect(true.B)
      dut.io.imem.resp.valid.expect(false.B)
      dut.io.imem.req.ready.expect(true.B)
      dut.clock.step()

      // 周期 2：imem 拿到监控程序指令，同时跳转去取刚刚写入 BaseRAM 的用户指令
      dut.io.imem.resp.valid.expect(true.B)
      dut.io.imem.resp.bits.rdata.expect(monInst.U)
      dut.io.imem.req.bits.addr.poke(usrInstAddr.U)
      dut.io.imem.req.ready.expect(true.B)
      dut.clock.step()

      // 周期 3：成功取回刚写入的用户程序指令
      dut.io.imem.req.valid.poke(false.B)
      dut.io.imem.resp.valid.expect(true.B)
      dut.io.imem.resp.bits.rdata.expect(newUsrInst.U)
    }
  }

  it should "support byte/half/word masked writes and little-endian binary loading" in {
    simulate(new SimMemorySys(smallCfg())) { dut =>
      resetDut(dut)

      val targetAddr = ExtRamBase + 0x100L
      loadBytesLittleEndian(dut, targetAddr, Array(0x44.toByte, 0x33.toByte, 0x22.toByte, 0x11.toByte))
      assert(debugReadWord(dut, targetAddr) == 0x11223344L)

      val writes = Seq(
        (targetAddr + 0L, 0x1, 0x000000aaL, 0x112233aaL),
        (targetAddr + 1L, 0x2, 0x0000bb00L, 0x1122bbaaL),
        (targetAddr + 2L, 0x4, 0x00cc0000L, 0x11ccbbaaL),
        (targetAddr + 3L, 0x8, 0xdd000000L, 0xddccbbaaL),
        (targetAddr + 0L, 0x3, 0x00005678L, 0xddcc5678L),
        (targetAddr + 2L, 0xc, 0x12340000L, 0x12345678L),
        (targetAddr + 0L, 0xf, 0xcafebabeL, 0xcafebabeL)
      )

      for ((addr, strb, wdata, expected) <- writes) {
        dut.io.dmem.req.valid.poke(true.B)
        dut.io.dmem.req.bits.wr.poke(true.B)
        dut.io.dmem.req.bits.addr.poke(addr.U)
        dut.io.dmem.req.bits.wstrb.poke(strb.U)
        dut.io.dmem.req.bits.wdata.poke(wdata.U)
        dut.io.dmem.req.ready.expect(true.B)
        dut.clock.step()

        // 背靠背写后立刻读，必须拿到最新写入值
        dut.io.dmem.resp.valid.expect(true.B)
        dut.io.dmem.resp.bits.rdata.expect(0.U)
        dut.io.dmem.req.bits.wr.poke(false.B)
        dut.io.dmem.req.bits.addr.poke(targetAddr.U)
        dut.io.dmem.req.bits.wstrb.poke(0.U)
        dut.io.dmem.req.ready.expect(true.B)
        dut.clock.step()

        dut.io.dmem.req.valid.poke(false.B)
        dut.io.dmem.resp.valid.expect(true.B)
        dut.io.dmem.resp.bits.rdata.expect(expected.U)
        dut.clock.step()
      }
    }
  }

  it should "enforce configurable multi-cycle latencies and hold response under backpressure" in {
    val cfg = smallCfg(baseRdLat = 3, baseWrLat = 2, extRdLat = 2, extWrLat = 3)
    simulate(new SimMemorySys(cfg)) { dut =>
      resetDut(dut)

      debugWriteWord(dut, BaseRamBase + 0x10L, 0xdeadbeefL)

      // 发起 BaseRAM 3 拍读请求
      dut.io.imem.req.valid.poke(true.B)
      dut.io.imem.req.bits.wr.poke(false.B)
      dut.io.imem.req.bits.addr.poke((BaseRamBase + 0x10L).U)
      dut.io.imem.req.ready.expect(true.B)
      dut.clock.step() // 第 1 拍结束：进入 sWait

      dut.io.imem.req.valid.poke(false.B)
      dut.io.imem.req.ready.expect(false.B)
      dut.io.imem.resp.valid.expect(false.B)
      dut.clock.step() // 第 2 拍结束：发起 SyncReadMem 读

      dut.io.imem.req.ready.expect(false.B)
      dut.io.imem.resp.valid.expect(false.B)
      // 在响应到来的那一拍故意拉低 resp.ready 测试保活反压
      dut.io.imem.resp.ready.poke(false.B)
      dut.clock.step() // 第 3 拍结束：进入 sResp

      // 连续反压 3 拍，数据必须稳定保持且不得丢失
      for (_ <- 0 until 3) {
        dut.io.imem.resp.valid.expect(true.B)
        dut.io.imem.resp.bits.rdata.expect("hdeadbeef".U)
        dut.io.imem.req.ready.expect(false.B)
        dut.clock.step()
      }

      // 释放反压，完成握手
      dut.io.imem.resp.ready.poke(true.B)
      dut.io.imem.resp.valid.expect(true.B)
      dut.io.imem.resp.bits.rdata.expect("hdeadbeef".U)
      dut.clock.step()
      dut.io.imem.resp.valid.expect(false.B)

      // 发起 ExtRAM 3 拍写请求，验证精确写延迟
      dut.io.dmem.req.valid.poke(true.B)
      dut.io.dmem.req.bits.wr.poke(true.B)
      dut.io.dmem.req.bits.addr.poke((ExtRamBase + 0x20L).U)
      dut.io.dmem.req.bits.wstrb.poke("b1111".U)
      dut.io.dmem.req.bits.wdata.poke("h1234abcd".U)
      dut.io.dmem.req.ready.expect(true.B)
      dut.clock.step() // 拍 1

      dut.io.dmem.req.valid.poke(false.B)
      dut.io.dmem.resp.valid.expect(false.B)
      dut.clock.step() // 拍 2

      dut.io.dmem.resp.valid.expect(false.B)
      dut.clock.step() // 拍 3

      dut.io.dmem.resp.valid.expect(true.B)
      dut.clock.step()

      assert(debugReadWord(dut, ExtRamBase + 0x20L) == 0x1234abcdL)
    }
  }

  it should "support MockUART RX/TX and status register polling through MemCrossbar" in {
    simulate(new SimMemorySys(smallCfg())) { dut =>
      resetDut(dut)

      // 初始状态：TX Ready = 1 (bit0), RX Data Ready = 0 (bit1)
      dut.io.dmem.req.valid.poke(true.B)
      dut.io.dmem.req.bits.wr.poke(false.B)
      dut.io.dmem.req.bits.addr.poke(UartStat.U)
      dut.clock.step()
      dut.io.dmem.req.valid.poke(false.B)
      dut.io.dmem.resp.valid.expect(true.B)
      dut.io.dmem.resp.bits.rdata.expect(0x1.U)
      dut.clock.step()

      // 从测试平台灌入两个串口字节 'A'、'B'
      for (ch <- Seq('A'.toInt, 'B'.toInt)) {
        dut.io.uartRx.valid.poke(true.B)
        dut.io.uartRx.bits.poke(ch.U)
        dut.io.uartRx.ready.expect(true.B)
        dut.clock.step()
      }
      dut.io.uartRx.valid.poke(false.B)

      // 状态寄存器 bit1 变为 1（RX Ready）
      dut.io.dmem.req.valid.poke(true.B)
      dut.io.dmem.req.bits.wr.poke(false.B)
      dut.io.dmem.req.bits.addr.poke(UartStat.U)
      dut.clock.step()
      dut.io.dmem.req.valid.poke(false.B)
      dut.io.dmem.resp.valid.expect(true.B)
      dut.io.dmem.resp.bits.rdata.expect(0x3.U)
      dut.clock.step()

      // CPU 依次读出 'A'、'B'
      for (expectedCh <- Seq('A'.toInt, 'B'.toInt)) {
        dut.io.dmem.req.valid.poke(true.B)
        dut.io.dmem.req.bits.wr.poke(false.B)
        dut.io.dmem.req.bits.addr.poke(UartData.U)
        dut.clock.step()
        dut.io.dmem.req.valid.poke(false.B)
        dut.io.dmem.resp.valid.expect(true.B)
        dut.io.dmem.resp.bits.rdata.expect(expectedCh.U)
        dut.clock.step()
      }

      // CPU 通过串口发出 "OK"
      for (ch <- Seq('O'.toInt, 'K'.toInt)) {
        dut.io.dmem.req.valid.poke(true.B)
        dut.io.dmem.req.bits.wr.poke(true.B)
        dut.io.dmem.req.bits.addr.poke(UartData.U)
        dut.io.dmem.req.bits.wstrb.poke("b0001".U)
        dut.io.dmem.req.bits.wdata.poke(ch.U)
        dut.clock.step()
        dut.io.dmem.req.valid.poke(false.B)
        dut.io.dmem.resp.valid.expect(true.B)
        dut.clock.step()
      }

      // 测试平台从 uartTx 依次取出 'O'、'K'
      dut.io.uartTx.ready.poke(true.B)
      for (expectedCh <- Seq('O'.toInt, 'K'.toInt)) {
        dut.io.uartTx.valid.expect(true.B)
        dut.io.uartTx.bits.expect(expectedCh.U)
        dut.clock.step()
      }
      dut.io.uartTx.valid.expect(false.B)
    }
  }

  it should "handle unmapped and out-of-range addresses gracefully without hanging" in {
    val cfg = smallCfg()
    simulate(new SimMemorySys(cfg)) { dut =>
      resetDut(dut)
      debugWriteWord(dut, BaseRamBase, 0x5a5a5a5aL)
      debugWriteWord(dut, ExtRamBase, 0xa5a5a5a5L)

      val badAddrs = Seq(
        0x00000000L,
        0x1c000000L,
        BaseRamBase + cfg.simBaseRamBytes.toLong,
        ExtRamBase + cfg.simExtRamBytes.toLong,
        0xfffffffcL
      )

      for (oob <- badAddrs) {
        dut.io.dmem.req.valid.poke(true.B)
        dut.io.dmem.req.bits.wr.poke(true.B)
        dut.io.dmem.req.bits.addr.poke(oob.U)
        dut.io.dmem.req.bits.wstrb.poke("b1111".U)
        dut.io.dmem.req.bits.wdata.poke("hffffffff".U)
        dut.io.dmem.req.ready.expect(true.B)
        dut.clock.step()

        dut.io.dmem.resp.valid.expect(true.B)
        dut.io.dmem.req.bits.wr.poke(false.B)
        dut.io.dmem.req.bits.wstrb.poke(0.U)
        dut.io.imem.req.valid.poke(true.B)
        dut.io.imem.req.bits.addr.poke(oob.U)
        dut.clock.step()

        dut.io.dmem.req.valid.poke(false.B)
        dut.io.imem.req.valid.poke(false.B)
        dut.io.dmem.resp.valid.expect(true.B)
        dut.io.dmem.resp.bits.rdata.expect(0.U)
        // 若两者落入同一 SRAM 越界区则 imem 会在下一拍受理，确保不挂死
        var waitCycles = 0
        while (!dut.io.imem.resp.valid.peek().litToBoolean && waitCycles < 5) {
          dut.clock.step()
          waitCycles += 1
        }
        if (dut.io.imem.resp.valid.peek().litToBoolean) {
          dut.io.imem.resp.bits.rdata.expect(0.U)
        }
        dut.clock.step()
      }

      assert(debugReadWord(dut, BaseRamBase) == 0x5a5a5a5aL)
      assert(debugReadWord(dut, ExtRamBase) == 0xa5a5a5a5L)
    }
  }

  it should "match reference model under randomized multi-cycle concurrent traffic with backpressure" in {
    val rng       = new Random(2026)
    val wordCount = 32
    val cfg       = SoCMemConfig(
      simBaseRamBytes = wordCount * 4,
      simExtRamBytes = wordCount * 4,
      baseRamReadLatency = 2,
      baseRamWriteLatency = 2,
      extRamReadLatency = 3,
      extRamWriteLatency = 2
    )

    val refBase = Array.fill(wordCount)(0L)
    val refExt  = Array.fill(wordCount)(0L)

    simulate(new SimMemorySys(cfg)) { dut =>
      resetDut(dut)

      for (idx <- 0 until wordCount) {
        val vb = rng.nextInt().toLong & 0xffffffffL
        val ve = rng.nextInt().toLong & 0xffffffffL
        refBase(idx) = vb
        refExt(idx) = ve
        debugWriteWord(dut, BaseRamBase + idx * 4L, vb)
        debugWriteWord(dut, ExtRamBase + idx * 4L, ve)
      }

      case class PendingReq(
        isExt: Boolean,
        word:  Int,
        wr:    Boolean,
        wstrb: Int,
        wdata: Long)

      var imemHeld: Option[PendingReq] = None
      var dmemHeld: Option[PendingReq] = None
      var imemExp:  Option[Long]       = None
      var dmemExp:  Option[Long]       = None

      def genImemReq(): PendingReq =
        PendingReq(isExt = rng.nextInt(4) == 0, word = rng.nextInt(wordCount), wr = false, wstrb = 0, wdata = 0L)

      def genDmemReq(): PendingReq = {
        val wr = rng.nextBoolean()
        PendingReq(
          isExt = rng.nextInt(4) != 0,
          word = rng.nextInt(wordCount),
          wr = wr,
          wstrb = if (wr) rng.nextInt(16) else 0,
          wdata = rng.nextInt().toLong & 0xffffffffL
        )
      }

      for (_ <- 0 until 400) {
        if (imemHeld.isEmpty && rng.nextBoolean()) imemHeld = Some(genImemReq())
        if (dmemHeld.isEmpty && rng.nextBoolean()) dmemHeld = Some(genDmemReq())

        val iRespReady = rng.nextInt(4) != 0
        val dRespReady = rng.nextInt(4) != 0
        dut.io.imem.resp.ready.poke(iRespReady.B)
        dut.io.dmem.resp.ready.poke(dRespReady.B)

        imemHeld match {
          case Some(r) =>
            val base = if (r.isExt) ExtRamBase else BaseRamBase
            dut.io.imem.req.valid.poke(true.B)
            dut.io.imem.req.bits.wr.poke(false.B)
            dut.io.imem.req.bits.addr.poke((base + r.word * 4L).U)
            dut.io.imem.req.bits.wstrb.poke(0.U)
            dut.io.imem.req.bits.wdata.poke(0.U)
          case None    =>
            dut.io.imem.req.valid.poke(false.B)
        }

        dmemHeld match {
          case Some(r) =>
            val base = if (r.isExt) ExtRamBase else BaseRamBase
            dut.io.dmem.req.valid.poke(true.B)
            dut.io.dmem.req.bits.wr.poke(r.wr.B)
            dut.io.dmem.req.bits.addr.poke((base + r.word * 4L + rng.nextInt(4)).U)
            dut.io.dmem.req.bits.wstrb.poke(r.wstrb.U)
            dut.io.dmem.req.bits.wdata.poke(r.wdata.U)
          case None    =>
            dut.io.dmem.req.valid.poke(false.B)
        }

        // 检查本拍响应（必须在 step 前根据组合逻辑结果验证）
        if (dut.io.imem.resp.valid.peek().litToBoolean) {
          assert(imemExp.isDefined, "Unexpected imem response")
          dut.io.imem.resp.bits.rdata.expect(imemExp.get.U)
          if (iRespReady) imemExp = None
        }
        if (dut.io.dmem.resp.valid.peek().litToBoolean) {
          assert(dmemExp.isDefined, "Unexpected dmem response")
          dut.io.dmem.resp.bits.rdata.expect(dmemExp.get.U)
          if (dRespReady) dmemExp = None
        }

        // 检查本拍请求是否握手成功，更新参考模型
        val iFire = imemHeld.isDefined && dut.io.imem.req.ready.peek().litToBoolean
        val dFire = dmemHeld.isDefined && dut.io.dmem.req.ready.peek().litToBoolean

        // 同一 RAM 上不会同时 fire，因此 dmem 与 imem 的参考状态更新无同址竞争
        if (dFire) {
          val r   = dmemHeld.get
          val arr = if (r.isExt) refExt else refBase
          if (r.wr) {
            var updated = arr(r.word)
            for (b <- 0 until 4 if ((r.wstrb >> b) & 1) != 0) {
              val mask = ~(0xffL << (8 * b))
              updated = (updated & mask) | (r.wdata & (0xffL << (8 * b)))
            }
            arr(r.word) = updated & 0xffffffffL
            dmemExp = Some(0L)
          } else {
            dmemExp = Some(arr(r.word))
          }
          dmemHeld = None
        }

        if (iFire) {
          val r   = imemHeld.get
          val arr = if (r.isExt) refExt else refBase
          imemExp = Some(arr(r.word))
          imemHeld = None
        }

        dut.clock.step()
      }
    }
  }
}

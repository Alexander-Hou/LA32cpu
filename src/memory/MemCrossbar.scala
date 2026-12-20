package memory

import chisel3._
import chisel3.util._
import common.Consts._

/*
  2 Master x 3 Slave 访存交叉开关（Crossbar）
  上游：imem（取指口）、dmem（数据访存口）
  下游：baseRam（BaseRAM）、extRam（ExtRAM）、uart（直连串口）
  调度规则：
  1. imem 与 dmem 访问不同从设备时完全并行，零冲突
  2. 两者同拍访问同一从设备时，dmem 优先（防止流水线后端反压导致死锁），imem 等待
  3. 每个主端口最多允许 1 笔在途请求（响应同拍握手时允许背靠背发下一笔），保证严格保序返回
  4. 越界/未映射地址由本地返回 1 拍响应（写忽略、读返 0），避免总线挂死
 */
class MemCrossbar(cfg: SoCMemConfig = SoCMemConfig()) extends Module {
  val io = IO(new Bundle {
    val imem = Flipped(new MemMasterIO)
    val dmem = Flipped(new MemMasterIO)

    val baseRam = new MemMasterIO
    val extRam  = new MemMasterIO
    val uart    = new MemMasterIO
  })

  object SlaveId extends ChiselEnum {
    val sBaseRam, sExtRam, sUart, sInvalid = Value
  } // 定义四种访问目标
  import SlaveId._

  // 译码函数
  def decodeTarget(addr: UInt): SlaveId.Type = {
    val isUart = (addr === cfg.uartDataAddr.U(ADDR_WIDTH.W)) || (addr === cfg.uartStatAddr.U(ADDR_WIDTH.W))
    MuxCase(
      sInvalid,
      Seq(
        cfg.baseRamRegion.contains(addr) -> sBaseRam,
        cfg.extRamRegion.contains(addr)  -> sExtRam,
        isUart                           -> sUart
      )
    )
  }

  // CPU 的角度：我有没有未完成的请求？我在等待谁？
  val imemPendValid = RegInit(false.B)  // 取指口是否正在等待响应
  val imemPendSlave = RegInit(sBaseRam) // 取值口正在等待哪个设备

  val dmemPendValid = RegInit(false.B)  // 数据口是否正在等待响应
  val dmemPendSlave = RegInit(sBaseRam) // 数据口正在等待哪个设备

  // 外设的角度：我有没有被占用？我在为谁服务？
  val baseOwnerValid  = RegInit(false.B) // BaseRAM 是否被占用
  val baseOwnerIsDmem = RegInit(false.B) // 0：imem，1：dmem

  val extOwnerValid  = RegInit(false.B) // ExtRAM 是否被占用
  val extOwnerIsDmem = RegInit(false.B) // 0：imem，1：dmen

  val uartOwnerValid  = RegInit(false.B) // URAT 是否被占用
  val uartOwnerIsDmem = RegInit(false.B) // 0：imem，1：dmen

  // -------------------- 响应通路 --------------------
  io.imem.resp.valid      := imemPendValid &&
    MuxLookup(imemPendSlave, false.B)(
      Seq(
        sBaseRam -> (baseOwnerValid && // BaseRAM 当前是否有尚未完成的事务
          !baseOwnerIsDmem &&     // BaseRAM 当前的使用者是否是 dmem
          io.baseRam.resp.valid), // BaseRAM 是否已经完成了这笔访问并准备好了响应
        sExtRam  -> (extOwnerValid &&
          !extOwnerIsDmem &&
          io.extRam.resp.valid),
        sUart    -> (uartOwnerValid &&
          !uartOwnerIsDmem &&
          io.uart.resp.valid),
        sInvalid -> true.B
      )
    )
  io.imem.resp.bits.rdata :=
    MuxLookup(imemPendSlave, 0.U(DATA_WIDTH.W))(
      Seq(
        sBaseRam -> io.baseRam.resp.bits.rdata,
        sExtRam  -> io.extRam.resp.bits.rdata,
        sUart    -> io.uart.resp.bits.rdata,
        sInvalid -> 0.U(DATA_WIDTH.W)
      )
    )

  io.dmem.resp.valid      := dmemPendValid &&
    MuxLookup(dmemPendSlave, false.B)(
      Seq(
        sBaseRam -> (baseOwnerValid &&
          baseOwnerIsDmem &&
          io.baseRam.resp.valid),
        sExtRam  -> (extOwnerValid &&
          extOwnerIsDmem &&
          io.extRam.resp.valid),
        sUart    -> (uartOwnerValid &&
          uartOwnerIsDmem &&
          io.uart.resp.valid),
        sInvalid -> true.B
      )
    )
  io.dmem.resp.bits.rdata :=
    MuxLookup(dmemPendSlave, 0.U(DATA_WIDTH.W))(
      Seq(
        sBaseRam -> io.baseRam.resp.bits.rdata,
        sExtRam  -> io.extRam.resp.bits.rdata,
        sUart    -> io.uart.resp.bits.rdata,
        sInvalid -> 0.U(DATA_WIDTH.W)
      )
    )

  io.baseRam.resp.ready := baseOwnerValid &&
    Mux(baseOwnerIsDmem, io.dmem.resp.ready, io.imem.resp.ready)
  io.extRam.resp.ready  := extOwnerValid &&
    Mux(extOwnerIsDmem, io.dmem.resp.ready, io.imem.resp.ready)
  io.uart.resp.ready    := uartOwnerValid &&
    Mux(uartOwnerIsDmem, io.dmem.resp.ready, io.imem.resp.ready)

  // -------------------- 请求通路 --------------------
  /*
    当前没有未完成的取指请求
    或者上一笔取指请求恰好在这一拍完成
    那么就允许发出新的取指请求
    背靠背访问（Back-to-Back Access）
    理想条件下吞吐率从每两拍一次访问提高到了每拍一次访问
    观察视角为 CPU 主端口
   */
  val imemCanIssue = !imemPendValid || io.imem.resp.fire
  val dmemCanIssue = !dmemPendValid || io.dmem.resp.fire

  // 地址译码
  val iTarget = decodeTarget(io.imem.req.bits.addr)
  val dTarget = decodeTarget(io.dmem.req.bits.addr)

  /*
    与前面分析的 imemCanIssue 和 dmemCanIssue 几乎完全一样
    观察视角为外设从端口
   */
  val baseCanTake = !baseOwnerValid || io.baseRam.resp.fire
  val extCanTake  = !extOwnerValid || io.extRam.resp.fire
  val uartCanTake = !uartOwnerValid || io.uart.resp.fire

  /*
    访问意图生成
    实际构成了一个 2 x 3 的访问矩阵
   */
  val dWantBase = io.dmem.req.valid && dmemCanIssue && (dTarget === sBaseRam)
  val dWantExt  = io.dmem.req.valid && dmemCanIssue && (dTarget === sExtRam)
  val dWantUart = io.dmem.req.valid && dmemCanIssue && (dTarget === sUart)

  val iWantBase = io.imem.req.valid && imemCanIssue && (iTarget === sBaseRam)
  val iWantExt  = io.imem.req.valid && imemCanIssue && (iTarget === sExtRam)
  val iWantUart = io.imem.req.valid && imemCanIssue && (iTarget === sUart)

  // 下游请求驱动（同从设备冲突时 dmem 优先）
  io.baseRam.req.valid := (dWantBase || iWantBase) && baseCanTake
  io.baseRam.req.bits  :=
    Mux(dWantBase, io.dmem.req.bits, io.imem.req.bits)

  io.extRam.req.valid := (dWantExt || iWantExt) && extCanTake
  io.extRam.req.bits  :=
    Mux(dWantExt, io.dmem.req.bits, io.imem.req.bits)

  io.uart.req.valid := (dWantUart || iWantUart) && uartCanTake
  io.uart.req.bits  :=
    Mux(dWantUart, io.dmem.req.bits, io.imem.req.bits)

  // 向 CPU 反馈 ready 信号
  io.dmem.req.ready := dmemCanIssue && MuxLookup(dTarget, false.B)(
    Seq(
      sBaseRam -> (baseCanTake && io.baseRam.req.ready),
      sExtRam  -> (extCanTake && io.extRam.req.ready),
      sUart    -> (uartCanTake && io.uart.req.ready),
      sInvalid -> true.B
    )
  )

  io.imem.req.ready := imemCanIssue && MuxLookup(iTarget, false.B)(
    Seq(
      sBaseRam -> (!dWantBase && baseCanTake && io.baseRam.req.ready),
      sExtRam  -> (!dWantExt && extCanTake && io.extRam.req.ready),
      sUart    -> (!dWantUart && uartCanTake && io.uart.req.ready),
      sInvalid -> true.B
    )
  )

  // -------------------- 状态更新 --------------------
  when(io.imem.req.fire) {
    imemPendValid := true.B
    imemPendSlave := iTarget
  }.elsewhen(io.imem.resp.fire) {
    imemPendValid := false.B
  }

  when(io.dmem.req.fire) {
    dmemPendValid := true.B
    dmemPendSlave := dTarget
  }.elsewhen(io.dmem.resp.fire) {
    dmemPendValid := false.B
  }

  when(io.baseRam.req.fire) {
    baseOwnerValid  := true.B
    baseOwnerIsDmem := dWantBase
  }.elsewhen(io.baseRam.resp.fire) {
    baseOwnerValid := false.B
  }

  when(io.extRam.req.fire) {
    extOwnerValid  := true.B
    extOwnerIsDmem := dWantExt
  }.elsewhen(io.extRam.resp.fire) {
    extOwnerValid := false.B
  }

  when(io.uart.req.fire) {
    uartOwnerValid  := true.B
    uartOwnerIsDmem := dWantUart
  }.elsewhen(io.uart.resp.fire) {
    uartOwnerValid := false.B
  }
}

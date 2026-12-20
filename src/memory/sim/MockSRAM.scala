package memory.sim

import chisel3._
import chisel3.util._
import common.Consts._
import memory._

/*
  单口仿真 SRAM（对应龙芯杯板载的一组 32 位异步 SRAM：BaseRAM 或 ExtRAM）
  特性：
  1. 支持参数化基址映射、容量、以及读写延迟（readLatency / writeLatency >= 1）
  2. 延迟为 1 时支持背靠背每拍 1 笔满吞吐；延迟 > 1 时通过 sWait 模拟高频下多周期片外访问
  3. 使用 SyncReadMem + Vec(4, UInt(8.W)) 支持字节写掩码（st.b / st.h / st.w）
  4. 响应通道支持 Decoupled 反压，下游暂停时自动锁存读数据避免丢失
 */
class MockSRAM(
  baseAddr:     BigInt,
  sizeBytes:    Int,
  readLatency:  Int = 1,
  writeLatency: Int = 1)
    extends Module {
  require(sizeBytes >= WORD_BYTES && (sizeBytes & (sizeBytes - 1)) == 0)
  require(readLatency >= 1)
  require(writeLatency >= 1)

  val io = IO(new Bundle {
    val mem   = Flipped(new MemMasterIO)
    val debug = new MemDebugIO
  })

  val wordCount    = sizeBytes / WORD_BYTES                     // 存储单元数
  val indexWidth   = log2Ceil(wordCount).max(1)                 // 存储单元索引位宽
  val maxWait      = (readLatency.max(writeLatency) - 2).max(0) // 最大等待计数值
  val waitCntWidth = log2Ceil(maxWait + 1).max(1)               // 等待计数器位宽

  // 创建单口字节掩码同步存储阵列（小端序）
  val mem = SyncReadMem(wordCount, Vec(WORD_BYTES, UInt(8.W)))

  /*
    CPU 发过来的写入数据类型是 UInt(32.W)
    而存储阵列要求的写入数据类型是 Vec(4, UInt(8.W))
    两者数据类型不同，需要转换函数
   */
  def wordToBytes(word: UInt): Vec[UInt] =
    VecInit((0 until WORD_BYTES).map(i => word(8 * i + 7, 8 * i)))

  def bytesToWord(bytes: Vec[UInt]): UInt =
    Cat(bytes.reverse)

  // 地址译码
  def decodeAddr(addr: UInt): (Bool, UInt) = {
    val offset  = addr - baseAddr.U(ADDR_WIDTH.W)
    val inRange = (addr >= baseAddr.U(ADDR_WIDTH.W)) &&
      (offset < sizeBytes.U((ADDR_WIDTH + 1).W))
    val wordIdx = if (wordCount == 1) 0.U(1.W) else offset(indexWidth + 1, 2)
    (inRange, wordIdx)
  }

  object State extends ChiselEnum {
    val sIdle, sWait, sResp = Value
  } // 对应空闲状态、等待状态、响应状态
  import State._

  val state   = RegInit(sIdle)               // 当前工作状态
  val waitCnt = RegInit(0.U(waitCntWidth.W)) // 等待计数器

  // 请求信息寄存器
  val reqWrReg      = RegInit(false.B)           // 读写类型：0 读，1 写
  val reqWordIdxReg = RegInit(0.U(indexWidth.W)) // 存储单元索引
  val reqWstrbReg   = RegInit(0.U(WORD_BYTES.W)) // 字节写掩码
  val reqWdataReg   = RegInit(0.U(DATA_WIDTH.W)) // 写入数据
  val reqInRangeReg = RegInit(false.B)           // 地址合法性

  // 响应信息寄存器
  val respIsWr        = RegInit(false.B)           // 当前响应是否对应写操作
  val respInRange     = RegInit(false.B)           // 当前响应对应的地址是否合法
  val respDataFromMem = RegInit(false.B)           // 响应数据来源选择：1 SRAM 输出，2 保存寄存器
  val holdRdataReg    = RegInit(0.U(DATA_WIDTH.W)) // 读数据保持寄存器（反压时）

  // Debug 读响应寄存器
  val debugRvalidReg  = RegInit(false.B) // 上一拍是否发起 Debug 读取
  val debugInRangeReg = RegInit(false.B) // 上一拍 Debug 地址是否合法

  // 存储阵列控制线
  val memReadEn    = WireDefault(false.B)                                 // 是否执行读取
  val memReadIdx   = WireDefault(0.U(indexWidth.W))                       // 读取哪个存储单元
  val memWriteEn   = WireDefault(false.B)                                 // 是否执行写入
  val memWriteIdx  = WireDefault(0.U(indexWidth.W))                       // 写入哪个存储单元
  val memWriteData = WireDefault(VecInit(Seq.fill(WORD_BYTES)(0.U(8.W)))) // 写入的数据
  val memWriteMask = WireDefault(VecInit(Seq.fill(WORD_BYTES)(false.B)))  // 允许写入哪些字节

  // 读取操作
  val memReadVec  = mem.read(memReadIdx, memReadEn)
  val memReadWord = bytesToWord(memReadVec)

  // 写入操作
  when(memWriteEn) {
    mem.write(memWriteIdx, memWriteData, memWriteMask)
  }

  // Debug 端口优先占用存储阵列，常规请求在 debug.en 拉高时暂停接收
  val (dbgInRange, dbgWordIdx) = decodeAddr(io.debug.addr)
  debugRvalidReg  := io.debug.en && !io.debug.wen
  debugInRangeReg := dbgInRange

  when(io.debug.en) {
    when(io.debug.wen) {
      when(dbgInRange) {
        memWriteEn   := true.B
        memWriteIdx  := dbgWordIdx
        memWriteData := wordToBytes(io.debug.wdata)
        memWriteMask := VecInit(Seq.fill(WORD_BYTES)(true.B))
      }
    }.otherwise {
      when(dbgInRange) {
        memReadEn  := true.B
        memReadIdx := dbgWordIdx
      }
    }
  }

  io.debug.rvalid := debugRvalidReg
  io.debug.rdata  := Mux(debugInRangeReg, memReadWord, 0.U(DATA_WIDTH.W))

  /*
    接受新的请求的时刻：
      当前处于空闲状态或
      当前处于响应状态并且上游准备接收响应
   */
  val canAccept = !io.debug.en &&
    (state === sIdle || (state === sResp && io.mem.resp.ready))
  io.mem.req.ready := canAccept

  io.mem.resp.valid      := state === sResp
  io.mem.resp.bits.rdata := Mux(
    respIsWr || !respInRange,
    0.U(DATA_WIDTH.W),
    Mux(respDataFromMem, memReadWord, holdRdataReg)
  )

  val req                      = io.mem.req.bits      // 获取请求内容
  val (reqInRange, reqWordIdx) = decodeAddr(req.addr) // 进行地址译码

  // 状态转移与阵列访问调度
  when(io.mem.req.fire) {
    // 接受新请求
    val isOneCycle = Mux(req.wr, (writeLatency == 1).B, (readLatency == 1).B)
    when(isOneCycle) {
      when(reqInRange) {
        when(req.wr) {
          memWriteEn   := true.B
          memWriteIdx  := reqWordIdx
          memWriteData := wordToBytes(req.wdata)
          memWriteMask := VecInit(req.wstrb.asBools)
        }.otherwise {
          memReadEn  := true.B
          memReadIdx := reqWordIdx
        }
      }
      state           := sResp
      respIsWr        := req.wr
      respInRange     := reqInRange
      respDataFromMem := !req.wr && reqInRange
    }.otherwise {
      reqWrReg      := req.wr
      reqWordIdxReg := reqWordIdx
      reqWstrbReg   := req.wstrb
      reqWdataReg   := req.wdata
      reqInRangeReg := reqInRange
      waitCnt       := Mux(
        req.wr,
        (writeLatency - 2).max(0).U(waitCntWidth.W),
        (readLatency - 2).max(0).U(waitCntWidth.W)
      )
      state         := sWait
    }
  }.elsewhen(state === sResp) {
    // 处理已有响应
    when(io.mem.resp.fire) {
      state := sIdle
    }.elsewhen(respDataFromMem) {
      // 下游未及时取走数据时（即发生反压）锁存 SyncReadMem 输出
      holdRdataReg    := memReadWord
      respDataFromMem := false.B
    }
  }.elsewhen(state === sWait) {
    // 处理等待中的响应
    when(!io.debug.en) {
      when(waitCnt === 0.U) {
        // 执行访存操作
        when(reqInRangeReg) {
          when(reqWrReg) {
            memWriteEn   := true.B
            memWriteIdx  := reqWordIdxReg
            memWriteData := wordToBytes(reqWdataReg)
            memWriteMask := VecInit(reqWstrbReg.asBools)
          }.otherwise {
            memReadEn  := true.B
            memReadIdx := reqWordIdxReg
          }
        }
        state           := sResp
        respIsWr        := reqWrReg
        respInRange     := reqInRangeReg
        respDataFromMem := !reqWrReg && reqInRangeReg
      }.otherwise {
        waitCnt := waitCnt - 1.U
      }
    }
  }
}

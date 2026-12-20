package memory

import chisel3._
import chisel3.util._
import common.Consts._

// 访存请求载荷（CPU 核 / Cache -> 内存系统）
class MemReq extends Bundle {
  val wr    = Bool()             // false: 读, true: 写
  val addr  = UInt(ADDR_WIDTH.W) // 32 位字节地址
  val wstrb = UInt(WORD_BYTES.W) // 4 位字节写掩码（高有效，支持 st.b/st.h/st.w）
  val wdata = UInt(DATA_WIDTH.W) // 32 位写数据
}

// 访存响应载荷（内存系统 -> CPU 核 / Cache）
class MemResp extends Bundle {
  val rdata = UInt(DATA_WIDTH.W) // 读回的 32 位整字
}

/*
  统一双向 Decoupled 访存接口（Master 视角：请求发、响应收）
  约定：
  1. 核、ICache/DCache、MemCrossbar、MockSRAM、未来片外 SRAM 控制器均复用此接口
  2. Master 不得让 req.valid 组合依赖 req.ready
  3. 一旦 req.fire 握手成功，该笔请求不可中途撤回（分支冲刷由发起方丢弃对应 resp）
 */
class MemMasterIO extends Bundle {
  val req  = Decoupled(new MemReq)
  val resp = Flipped(Decoupled(new MemResp))
}

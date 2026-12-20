package core.fu

import chisel3._
import chisel3.util._
import common.Consts._

object BRUOp extends ChiselEnum {
  val BEQ, BNE, BLT, BGE, BLTU, BGEU, B, BL, JIRL = Value
}

// 面向未来 BPU（BTB / TAGE / RAS / 间接预测）的分支语义分类
object BranchType extends ChiselEnum {
  val COND, JUMP, CALL, ICALL, RET, INDIRECT = Value
}

// 前端 BPU 预测结果（未接 BPU 时外部固定喂 taken = false, target = 0）
class BranchPredInfo extends Bundle {
  val taken  = Bool()
  val target = UInt(PC_WIDTH.W)
}

class BRUInput extends Bundle {
  val src1    = UInt(DATA_WIDTH.W)     // GR[rj]：条件比较左操作数 / JIRL 基址
  val src2    = UInt(DATA_WIDTH.W)     // GR[rd]：条件比较右操作数
  val pc      = UInt(PC_WIDTH.W)       // 当前分支指令 PC
  val imm     = UInt(DATA_WIDTH.W)     // ImmGen 输出（已左移 2 位并符号扩展）
  val op      = BRUOp()
  val rs1Addr = UInt(GPR_ADDR_WIDTH.W) // rj 地址（用于识别 RET）
  val rdAddr  = UInt(GPR_ADDR_WIDTH.W) // rd 地址（用于识别 ICALL / RET）
  val pred    = new BranchPredInfo
}

class BRUOutput extends Bundle {
  val result         = UInt(DATA_WIDTH.W) // pc + 4，给 BL/JIRL 使用的链接地址
  val taken          = Bool()             // 实际是否跳转
  val target         = UInt(PC_WIDTH.W)   // 实际跳转目标（保留低 2 位，JIRL 非对齐由 IFU 报 ADEF）
  val brType         = BranchType()       // 分支类型（供 BTB 标记与 BPU 分流训练）
  val mispredict     = Bool()             // 是否预测错误（由 EXU 门控后触发冲刷）
  val redirectTarget = UInt(PC_WIDTH.W)   // 正确下一条 PC
}

class BRUIO extends Bundle {
  val in  = Input(new BRUInput)
  val out = Output(new BRUOutput)
}

class BRU extends Module {
  val io = IO(new BRUIO)

  val (src1, src2, pc, imm, op) = (io.in.src1, io.in.src2, io.in.pc, io.in.imm, io.in.op)

  // 条件比较：共享一条减法链
  val eq  = src1 === src2                             // 与有符号、无符号解释无关，只判断 32 位是否完全一致
  val sub = Cat(0.U(1.W), src1) - Cat(0.U(1.W), src2) // 减法进位链
  val ltu = sub(DATA_WIDTH)                           // 无符号小于
  val lt  =
    Mux(src1(DATA_WIDTH - 1) === src2(DATA_WIDTH - 1), sub(DATA_WIDTH - 1), src1(DATA_WIDTH - 1)) // 有符号小于

  // 根据操作码确定是否跳转，B/BL/JIRL 为无条件跳转
  val taken = MuxLookup(op, true.B)(
    Seq(
      BRUOp.BEQ  -> eq,
      BRUOp.BNE  -> !eq,
      BRUOp.BLT  -> lt,
      BRUOp.BGE  -> !lt,
      BRUOp.BLTU -> ltu,
      BRUOp.BGEU -> !ltu
    )
  )

  // 地址计算：JIRL 以 rj 为基址，其余以 PC 为基址；顺序后继为 PC + 4
  val base        = Mux(op === BRUOp.JIRL, src1, pc)
  val target      = base + imm
  val fallThrough = pc + INST_BYTES.U

  // 无进位链加法判等：base + imm == pred.target 等价于 base + imm + ~pred.target == 全 1
  // 经 3-2 压缩为 csaSum/csaCarry 后逐位异或全与，避免将 32 位加法链与比较链串联
  val invertedPredTarget = ~io.in.pred.target
  val csaSum             = base ^ imm ^ invertedPredTarget
  val csaCarry           =
    Cat(((base & imm) | (base & invertedPredTarget) | (imm & invertedPredTarget))(DATA_WIDTH - 2, 0), 0.U(1.W))
  val targetMatch        = (csaSum ^ csaCarry).andR

  // JIRL 按 ABI 细分：rd=1 -> ICALL；rd=0, rj=1, imm=0 -> RET；其余 -> INDIRECT
  val jirlType = Mux(
    io.in.rdAddr === 1.U,
    BranchType.ICALL,
    Mux(io.in.rdAddr === 0.U && io.in.rs1Addr === 1.U && imm === 0.U, BranchType.RET, BranchType.INDIRECT)
  )
  val brType   = MuxLookup(op, BranchType.COND)(
    Seq(
      BRUOp.B    -> BranchType.JUMP,
      BRUOp.BL   -> BranchType.CALL,
      BRUOp.JIRL -> jirlType
    )
  )

  io.out.result         := fallThrough
  io.out.taken          := taken
  io.out.target         := target
  io.out.brType         := brType
  io.out.mispredict     := (taken =/= io.in.pred.taken) || (taken && !targetMatch)
  io.out.redirectTarget := Mux(taken, target, fallThrough)
}

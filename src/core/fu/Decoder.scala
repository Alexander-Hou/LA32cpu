package core.fu

import chisel3._
import chisel3.util._
import common.Consts._
import common.Instructions._

// 功能单元类型及各单元内部操作码（统一打包至 4-bit fuOp）
object FuType extends ChiselEnum { val ALU, MUL, DIV, BRU, LSU, CSR, SYS = Value                                   }
object LSUOp  extends ChiselEnum { val LD_B, LD_H, LD_W, LD_BU, LD_HU, ST_B, ST_H, ST_W, PRELD, LL_W, SC_W = Value }
object CSROp  extends ChiselEnum { val RD, WR, XCHG, RDCNTVL, RDCNTVH, RDCNTID = Value                             }
object SYSOp  extends ChiselEnum { val SYSCALL, BREAK, ERTN, IDLE, DBAR, IBAR, CACOP = Value                       }

object Decoder {
  val FU_OP_WIDTH = 4
}

class DecoderInput extends Bundle {
  val inst = UInt(INST_WIDTH.W)
}

class DecoderOutput extends Bundle {
  val instSupported = Bool()                      // 是否识别为支持的指令
  val fuType        = FuType()                    // 目标功能单元
  val fuOp          = UInt(Decoder.FU_OP_WIDTH.W) // 功能单元内操作码
  val immType       = ImmType()                   // 立即数格式（送往 ImmGen）
  val src1IsPc      = Bool()                      // true: PC, false: rj
  val src2IsImm     = Bool()                      // true: imm, false: rk/rd
  val rs1En         = Bool()                      // 是否读源寄存器 1（rj）
  val rs1Addr       = UInt(GPR_ADDR_WIDTH.W)      // 源寄存器 1 编号，取指令的 rj 字段
  val rs2En         = Bool()                      // 是否读源寄存器 2（rk 或 rd）
  val rs2Addr       = UInt(GPR_ADDR_WIDTH.W)      // 源寄存器 2 编号，根据指令取 rk 或 rd 字段
  val regWen        = Bool()                      // 是否需要写回通用寄存器；目的寄存器为 r0 时置 false
  val rdAddr        = UInt(GPR_ADDR_WIDTH.W)      // 写回寄存器编号：通常取 rd，BL 固定为 1，RDCNTID 取 rj
}

class DecoderIO extends Bundle {
  val in  = Input(new DecoderInput)
  val out = Output(new DecoderOutput)
}

// LA32R 平面查表译码器
class Decoder extends Module {
  val io = IO(new DecoderIO)

  val inst = io.in.inst
  val rd   = inst(4, 0)
  val rj   = inst(9, 5)
  val rk   = inst(14, 10)

  // 定义译码规则
  case class Rule(
    fu:        FuType.Type,                 // 指定功能单元
    op:        ChiselEnum#Type,             // 指定操作
    imm:       ImmType.Type = ImmType.NONE, // 指定立即数格式
    usePc:     Boolean = false,             // 源 1 是否选 PC
    useImm:    Boolean = false,             // 源 2 是否选立即数
    rs1:       Boolean = false,             // 是否需要读取源寄存器 1
    rs2:       Boolean = false,             // 是否需要读取源寄存器 2
    rs2IsRd:   Boolean = false,             // 第二个读口读那个寄存器（ture 取 rd，否则取 rk）
    writesGpr: Boolean = false,             // 决定是否需要写回寄存器
    rdSel:     Int = 0                      // 结果写回哪个寄存器（选择值 0,1,2 分别对应 rd,r1,rj）
  )

  // 辅助函数
  // 三寄存器 ALU 指令规则
  def alu3R(op: ALUOp.Type) =
    Rule(FuType.ALU, op, rs1 = true, rs2 = true, writesGpr = true)

  // 带立即数的 ALU 指令规则
  def aluImm(op: ALUOp.Type, imm: ImmType.Type) =
    Rule(FuType.ALU, op, imm = imm, useImm = true, rs1 = true, writesGpr = true)

  // 三寄存器乘法指令规则
  def mul3R(op: MulOp.Type) =
    Rule(FuType.MUL, op, rs1 = true, rs2 = true, writesGpr = true)

  // 三寄存器除法指令规则
  def div3R(op: DivOp.Type) =
    Rule(FuType.DIV, op, rs1 = true, rs2 = true, writesGpr = true)

  // 条件分支指令规则
  def brCond(op: BRUOp.Type) =
    Rule(FuType.BRU, op, imm = ImmType.OFFS16, rs1 = true, rs2 = true, rs2IsRd = true)

  // 加载指令规则
  def load(op: LSUOp.Type, imm: ImmType.Type = ImmType.SI12) =
    Rule(FuType.LSU, op, imm = imm, useImm = true, rs1 = true, writesGpr = true)

  // 储存指令规则
  def store(op: LSUOp.Type, imm: ImmType.Type = ImmType.SI12, wen: Boolean = false) =
    Rule(FuType.LSU, op, imm = imm, useImm = true, rs1 = true, rs2 = true, rs2IsRd = true, writesGpr = wen)

  // 指令表：把编码规则与规则配对
  // 仅 RDCNTID_W 与 CSRXCHG 需附加 rj 条件消歧
  val table: Seq[(Bool, Rule)] = Seq(
    // ---- 2.2.1 算术运算类 ----
    (inst === ADD_W)     -> alu3R(ALUOp.ADD),
    (inst === SUB_W)     -> alu3R(ALUOp.SUB),
    (inst === ADDI_W)    -> aluImm(ALUOp.ADD, ImmType.SI12),
    (inst === LU12I_W)   ->
      Rule(FuType.ALU, ALUOp.COPY_B, imm = ImmType.SI20, useImm = true, writesGpr = true),
    (inst === SLT)       -> alu3R(ALUOp.SLT),
    (inst === SLTU)      -> alu3R(ALUOp.SLTU),
    (inst === SLTI)      -> aluImm(ALUOp.SLT, ImmType.SI12),
    (inst === SLTUI)     -> aluImm(ALUOp.SLTU, ImmType.SI12),
    (inst === PCADDU12I) ->
      Rule(FuType.ALU, ALUOp.ADD, imm = ImmType.SI20, usePc = true, useImm = true, writesGpr = true),
    (inst === AND)       -> alu3R(ALUOp.AND),
    (inst === OR)        -> alu3R(ALUOp.OR),
    (inst === NOR)       -> alu3R(ALUOp.NOR),
    (inst === XOR)       -> alu3R(ALUOp.XOR),
    (inst === ANDI)      -> aluImm(ALUOp.AND, ImmType.UI12),
    (inst === ORI)       -> aluImm(ALUOp.OR, ImmType.UI12),
    (inst === XORI)      -> aluImm(ALUOp.XOR, ImmType.UI12),
    (inst === MUL_W)     -> mul3R(MulOp.MUL),
    (inst === MULH_W)    -> mul3R(MulOp.MULH),
    (inst === MULH_WU)   -> mul3R(MulOp.MULHU),
    (inst === DIV_W)     -> div3R(DivOp.DIV),
    (inst === MOD_W)     -> div3R(DivOp.MOD),
    (inst === DIV_WU)    -> div3R(DivOp.DIVU),
    (inst === MOD_WU)    -> div3R(DivOp.MODU),

    // ---- 2.2.2 移位运算类 ----
    (inst === SLL_W)  -> alu3R(ALUOp.SLL),
    (inst === SRL_W)  -> alu3R(ALUOp.SRL),
    (inst === SRA_W)  -> alu3R(ALUOp.SRA),
    (inst === SLLI_W) -> aluImm(ALUOp.SLL, ImmType.UI5),
    (inst === SRLI_W) -> aluImm(ALUOp.SRL, ImmType.UI5),
    (inst === SRAI_W) -> aluImm(ALUOp.SRA, ImmType.UI5),

    // ---- 2.2.3 转移指令 ----
    (inst === BEQ)  -> brCond(BRUOp.BEQ),
    (inst === BNE)  -> brCond(BRUOp.BNE),
    (inst === BLT)  -> brCond(BRUOp.BLT),
    (inst === BGE)  -> brCond(BRUOp.BGE),
    (inst === BLTU) -> brCond(BRUOp.BLTU),
    (inst === BGEU) -> brCond(BRUOp.BGEU),
    (inst === B)    ->
      Rule(FuType.BRU, BRUOp.B, imm = ImmType.OFFS26, usePc = true, useImm = true),
    (inst === BL)   ->
      Rule(FuType.BRU, BRUOp.BL, imm = ImmType.OFFS26, usePc = true, useImm = true, writesGpr = true, rdSel = 1),
    (inst === JIRL) ->
      Rule(FuType.BRU, BRUOp.JIRL, imm = ImmType.OFFS16, useImm = true, rs1 = true, writesGpr = true),

    // ---- 2.2.4 普通访存 & 2.2.5 原子访存 ----
    (inst === LD_B)  -> load(LSUOp.LD_B),
    (inst === LD_H)  -> load(LSUOp.LD_H),
    (inst === LD_W)  -> load(LSUOp.LD_W),
    (inst === LD_BU) -> load(LSUOp.LD_BU),
    (inst === LD_HU) -> load(LSUOp.LD_HU),
    (inst === ST_B)  -> store(LSUOp.ST_B),
    (inst === ST_H)  -> store(LSUOp.ST_H),
    (inst === ST_W)  -> store(LSUOp.ST_W),
    (inst === PRELD) ->
      Rule(FuType.LSU, LSUOp.PRELD, imm = ImmType.SI12, useImm = true, rs1 = true),
    (inst === LL_W)  -> load(LSUOp.LL_W, ImmType.SI14),
    (inst === SC_W)  -> store(LSUOp.SC_W, ImmType.SI14, wen = true),

    // ---- 2.2.6 栅障 & 2.2.7 杂项 ----
    (inst === DBAR)                ->
      Rule(FuType.SYS, SYSOp.DBAR),
    (inst === IBAR)                ->
      Rule(FuType.SYS, SYSOp.IBAR),
    (inst === SYSCALL)             ->
      Rule(FuType.SYS, SYSOp.SYSCALL),
    (inst === BREAK)               ->
      Rule(FuType.SYS, SYSOp.BREAK),
    (inst === RDCNTVL_W)           ->
      Rule(FuType.CSR, CSROp.RDCNTVL, writesGpr = true),
    (inst === RDCNTVH_W)           ->
      Rule(FuType.CSR, CSROp.RDCNTVH, writesGpr = true),
    (inst === RDCNTID_W && rj.orR) ->
      Rule(FuType.CSR, CSROp.RDCNTID, writesGpr = true, rdSel = 2),

    // ---- 4.2 特权指令（不含 TLB/MMU） ----
    (inst === CSRRD)                   ->
      Rule(FuType.CSR, CSROp.RD, writesGpr = true),
    (inst === CSRWR)                   ->
      Rule(FuType.CSR, CSROp.WR, rs2 = true, rs2IsRd = true, writesGpr = true),
    (inst === CSRXCHG && rj(4, 1).orR) ->
      Rule(FuType.CSR, CSROp.XCHG, rs1 = true, rs2 = true, rs2IsRd = true, writesGpr = true),
    (inst === CACOP)                   ->
      Rule(FuType.SYS, SYSOp.CACOP, imm = ImmType.SI12, useImm = true, rs1 = true),
    (inst === ERTN)                    ->
      Rule(FuType.SYS, SYSOp.ERTN),
    (inst === IDLE)                    ->
      Rule(FuType.SYS, SYSOp.IDLE)
  )

  // 各指令规则并行匹配，要求最多一条命中
  // 每个输出位由相关规则的命中信号做 OR 得到，不按表项顺序设置优先级
  // 判断当前输入的指令，是否具有指定的某个属性，输出一个硬件布尔信号
  def anyOf(pred: (Rule => Boolean)): Bool = {
    val hits = table.collect { case (h, r) if pred(r) => h }
    if (hits.isEmpty) false.B else VecInit(hits).asUInt.orR
  }

  // 在规则互斥的前提下，把当前命中规则里的某个数值编码，输出一个多位硬件信号
  def bitsOf(width: Int, valueOf: (Rule => Int)): UInt =
    VecInit((0 until width).map(b => anyOf(r => ((valueOf(r) >> b) & 1) != 0))).asUInt

  val rs2IsRd = anyOf(_.rs2IsRd)
  val rdAddr  = Mux(anyOf(_.rdSel == 1), 1.U(GPR_ADDR_WIDTH.W), Mux(anyOf(_.rdSel == 2), rj, rd))

  io.out.instSupported :=
    VecInit(table.map(_._1)).asUInt.orR
  io.out.fuType        :=
    FuType.safe(bitsOf(FuType.getWidth, _.fu.litValue.toInt))._1
  io.out.fuOp          :=
    bitsOf(Decoder.FU_OP_WIDTH, _.op.litValue.toInt)
  io.out.immType       :=
    ImmType.safe(bitsOf(ImmType.getWidth, _.imm.litValue.toInt))._1
  io.out.src1IsPc      := anyOf(_.usePc)
  io.out.src2IsImm     := anyOf(_.useImm)
  io.out.rs1En         := anyOf(_.rs1)
  io.out.rs2En         := anyOf(_.rs2)
  io.out.rs1Addr       := rj
  io.out.rs2Addr       := Mux(rs2IsRd, rd, rk)
  io.out.rdAddr        := rdAddr
  io.out.regWen        :=
    anyOf(_.writesGpr) && (rdAddr =/= ZERO_REG_ADDR)
}

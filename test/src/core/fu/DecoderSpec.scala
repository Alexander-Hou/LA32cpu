package core.fu

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class DecoderSpec extends AnyFlatSpec with ChiselSim {

  // ---- LA32R 指令编码构造辅助函数 ----
  def enc3R(op17: Int, rk: Int, rj: Int, rd: Int): Long =
    ((op17.toLong & 0x1ffffL) << 15) | ((rk & 0x1f) << 10) | ((rj & 0x1f) << 5) | (rd & 0x1f)

  def enc2RI12(op10: Int, imm12: Int, rj: Int, rd: Int): Long =
    ((op10.toLong & 0x3ffL) << 22) | ((imm12 & 0xfff) << 10) | ((rj & 0x1f) << 5) | (rd & 0x1f)

  def enc2RI14(op8: Int, imm14: Int, rj: Int, rd: Int): Long =
    ((op8.toLong & 0xffL) << 24) | ((imm14 & 0x3fff) << 10) | ((rj & 0x1f) << 5) | (rd & 0x1f)

  def enc2RI16(op6: Int, offs16: Int, rj: Int, rd: Int): Long =
    ((op6.toLong & 0x3fL) << 26) | ((offs16 & 0xffff) << 10) | ((rj & 0x1f) << 5) | (rd & 0x1f)

  def enc1RI20(op7: Int, si20: Int, rd: Int): Long =
    ((op7.toLong & 0x7fL) << 25) | ((si20 & 0xfffff) << 5) | (rd & 0x1f)

  def encI26(op6: Int, offs26: Int): Long = {
    val lo16 = offs26 & 0xffff
    val hi10 = (offs26 >>> 16) & 0x3ff
    ((op6.toLong & 0x3fL) << 26) | (lo16 << 10) | hi10
  }

  def encImm15(op17: Int, imm15: Int): Long =
    ((op17.toLong & 0x1ffffL) << 15) | (imm15 & 0x7fff)

  def encCSR(csrNum: Int, rj: Int, rd: Int): Long =
    (0x04L << 24) | ((csrNum & 0x3fff) << 10) | ((rj & 0x1f) << 5) | (rd & 0x1f)

  case class Expected(
    name:      String,
    inst:      Long,
    fuType:    FuType.Type,
    fuOp:      Int,
    immType:   ImmType.Type = ImmType.NONE,
    src1IsPc:  Boolean = false,
    src2IsImm: Boolean = false,
    rs1En:     Boolean = false,
    rs2En:     Boolean = false,
    rs1Addr:   Int = 0,
    rs2Addr:   Int = 0,
    regWen:    Boolean = false,
    rdAddr:    Int = 0)

  def check(dut: Decoder, e: Expected): Unit = {
    dut.io.in.inst.poke(e.inst.U(32.W))
    val ctx = s"${e.name} (inst=0x${e.inst.toHexString})"
    dut.io.out.instSupported.expect(true.B, s"$ctx valid")
    dut.io.out.fuType.expect(e.fuType, s"$ctx fuType")
    dut.io.out.fuOp.expect(e.fuOp.U, s"$ctx fuOp")
    dut.io.out.immType.expect(e.immType, s"$ctx immType")
    dut.io.out.src1IsPc.expect(e.src1IsPc.B, s"$ctx src1IsPc")
    dut.io.out.src2IsImm.expect(e.src2IsImm.B, s"$ctx src2IsImm")
    dut.io.out.rs1En.expect(e.rs1En.B, s"$ctx rs1En")
    dut.io.out.rs2En.expect(e.rs2En.B, s"$ctx rs2En")
    dut.io.out.rs1Addr.expect(e.rs1Addr.U, s"$ctx rs1Addr")
    dut.io.out.rs2Addr.expect(e.rs2Addr.U, s"$ctx rs2Addr")
    dut.io.out.regWen.expect(e.regWen.B, s"$ctx regWen")
    dut.io.out.rdAddr.expect(e.rdAddr.U, s"$ctx rdAddr")
  }

  behavior.of("Decoder")

  it should "decode all 62 LA32R benchmark instructions accurately" in {
    val rj = 5
    val rk = 9
    val rd = 12

    val cases = Seq(
      // ---- 2.2.1 算术运算类指令 (23) ----
      Expected(
        "ADD.W",
        enc3R(0x0020, rk, rj, rd),
        FuType.ALU,
        ALUOp.ADD.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SUB.W",
        enc3R(0x0022, rk, rj, rd),
        FuType.ALU,
        ALUOp.SUB.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "ADDI.W",
        enc2RI12(0x00a, 0x123, rj, rd),
        FuType.ALU,
        ALUOp.ADD.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x123 & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "LU12I.W",
        enc1RI20(0x0a, 0xabcde, rd),
        FuType.ALU,
        ALUOp.COPY_B.litValue.toInt,
        ImmType.SI20,
        src2IsImm = true,
        rs1Addr = 0xabcde & 0x1f,
        rs2Addr = (0xabcde >> 5) & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SLT",
        enc3R(0x0024, rk, rj, rd),
        FuType.ALU,
        ALUOp.SLT.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SLTU",
        enc3R(0x0025, rk, rj, rd),
        FuType.ALU,
        ALUOp.SLTU.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SLTI",
        enc2RI12(0x008, 0xfff, rj, rd),
        FuType.ALU,
        ALUOp.SLT.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SLTUI",
        enc2RI12(0x009, 0xfff, rj, rd),
        FuType.ALU,
        ALUOp.SLTU.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "PCADDU12I",
        enc1RI20(0x0e, 0x12345, rd),
        FuType.ALU,
        ALUOp.ADD.litValue.toInt,
        ImmType.SI20,
        src1IsPc = true,
        src2IsImm = true,
        rs1Addr = 0x12345 & 0x1f,
        rs2Addr = (0x12345 >> 5) & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "AND",
        enc3R(0x0029, rk, rj, rd),
        FuType.ALU,
        ALUOp.AND.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "OR",
        enc3R(0x002a, rk, rj, rd),
        FuType.ALU,
        ALUOp.OR.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "NOR",
        enc3R(0x0028, rk, rj, rd),
        FuType.ALU,
        ALUOp.NOR.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "XOR",
        enc3R(0x002b, rk, rj, rd),
        FuType.ALU,
        ALUOp.XOR.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "ANDI",
        enc2RI12(0x00d, 0x055, rj, rd),
        FuType.ALU,
        ALUOp.AND.litValue.toInt,
        ImmType.UI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x055 & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "ORI",
        enc2RI12(0x00e, 0x0aa, rj, rd),
        FuType.ALU,
        ALUOp.OR.litValue.toInt,
        ImmType.UI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x0aa & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "XORI",
        enc2RI12(0x00f, 0x0ff, rj, rd),
        FuType.ALU,
        ALUOp.XOR.litValue.toInt,
        ImmType.UI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x0ff & 0x1f,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "MUL.W",
        enc3R(0x0038, rk, rj, rd),
        FuType.MUL,
        MulOp.MUL.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "MULH.W",
        enc3R(0x0039, rk, rj, rd),
        FuType.MUL,
        MulOp.MULH.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "MULH.WU",
        enc3R(0x003a, rk, rj, rd),
        FuType.MUL,
        MulOp.MULHU.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "DIV.W",
        enc3R(0x0040, rk, rj, rd),
        FuType.DIV,
        DivOp.DIV.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "MOD.W",
        enc3R(0x0041, rk, rj, rd),
        FuType.DIV,
        DivOp.MOD.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "DIV.WU",
        enc3R(0x0042, rk, rj, rd),
        FuType.DIV,
        DivOp.DIVU.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "MOD.WU",
        enc3R(0x0043, rk, rj, rd),
        FuType.DIV,
        DivOp.MODU.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),

      // ---- 2.2.2 移位运算类指令 (6) ----
      Expected(
        "SLL.W",
        enc3R(0x002e, rk, rj, rd),
        FuType.ALU,
        ALUOp.SLL.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SRL.W",
        enc3R(0x002f, rk, rj, rd),
        FuType.ALU,
        ALUOp.SRL.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SRA.W",
        enc3R(0x0030, rk, rj, rd),
        FuType.ALU,
        ALUOp.SRA.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rk,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SLLI.W",
        enc3R(0x0081, 17, rj, rd),
        FuType.ALU,
        ALUOp.SLL.litValue.toInt,
        ImmType.UI5,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 17,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SRLI.W",
        enc3R(0x0089, 18, rj, rd),
        FuType.ALU,
        ALUOp.SRL.litValue.toInt,
        ImmType.UI5,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 18,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SRAI.W",
        enc3R(0x0091, 19, rj, rd),
        FuType.ALU,
        ALUOp.SRA.litValue.toInt,
        ImmType.UI5,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 19,
        regWen = true,
        rdAddr = rd
      ),

      // ---- 2.2.3 转移指令 (9) ----
      Expected(
        "BEQ",
        enc2RI16(0x16, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BEQ.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "BNE",
        enc2RI16(0x17, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BNE.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "BLT",
        enc2RI16(0x18, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BLT.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "BGE",
        enc2RI16(0x19, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BGE.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "BLTU",
        enc2RI16(0x1a, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BLTU.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "BGEU",
        enc2RI16(0x1b, 0x0010, rj, rd),
        FuType.BRU,
        BRUOp.BGEU.litValue.toInt,
        ImmType.OFFS16,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "B",
        encI26(0x14, 0x0123456),
        FuType.BRU,
        BRUOp.B.litValue.toInt,
        ImmType.OFFS26,
        src1IsPc = true,
        src2IsImm = true,
        rs1Addr = ((0x0123456 >>> 16) >> 5) & 0x1f,
        rs2Addr = 0x16,
        rdAddr = (0x0123456 >>> 16) & 0x1f
      ),
      Expected(
        "BL",
        encI26(0x15, 0x0123456),
        FuType.BRU,
        BRUOp.BL.litValue.toInt,
        ImmType.OFFS26,
        src1IsPc = true,
        src2IsImm = true,
        rs1Addr = ((0x0123456 >>> 16) >> 5) & 0x1f,
        rs2Addr = 0x16,
        regWen = true,
        rdAddr = 1
      ),
      Expected(
        "JIRL",
        enc2RI16(0x13, 0x0020, rj, rd),
        FuType.BRU,
        BRUOp.JIRL.litValue.toInt,
        ImmType.OFFS16,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x00,
        regWen = true,
        rdAddr = rd
      ),

      // ---- 2.2.4 普通访存指令 (9) ----
      Expected(
        "LD.B",
        enc2RI12(0x0a0, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.LD_B.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "LD.H",
        enc2RI12(0x0a1, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.LD_H.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "LD.W",
        enc2RI12(0x0a2, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.LD_W.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "LD.BU",
        enc2RI12(0x0a8, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.LD_BU.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "LD.HU",
        enc2RI12(0x0a9, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.LD_HU.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "ST.B",
        enc2RI12(0x0a4, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.ST_B.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "ST.H",
        enc2RI12(0x0a5, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.ST_H.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "ST.W",
        enc2RI12(0x0a6, 0x004, rj, rd),
        FuType.LSU,
        LSUOp.ST_W.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        rdAddr = rd
      ),
      Expected(
        "PRELD",
        enc2RI12(0x0ab, 0x004, rj, 0),
        FuType.LSU,
        LSUOp.PRELD.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x04
      ),

      // ---- 2.2.5 原子访存指令 (2) ----
      Expected(
        "LL.W",
        enc2RI14(0x20, 0x0008, rj, rd),
        FuType.LSU,
        LSUOp.LL_W.litValue.toInt,
        ImmType.SI14,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x08,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "SC.W",
        enc2RI14(0x21, 0x0008, rj, rd),
        FuType.LSU,
        LSUOp.SC_W.litValue.toInt,
        ImmType.SI14,
        src2IsImm = true,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        regWen = true,
        rdAddr = rd
      ),

      // ---- 2.2.6 栅障指令 (2) ----
      Expected("DBAR", encImm15(0x070e4, 0x0000), FuType.SYS, SYSOp.DBAR.litValue.toInt),
      Expected("IBAR", encImm15(0x070e5, 0x0000), FuType.SYS, SYSOp.IBAR.litValue.toInt),

      // ---- 2.2.7 其它杂项指令 (5) ----
      Expected("SYSCALL", encImm15(0x0056, 0x0001), FuType.SYS, SYSOp.SYSCALL.litValue.toInt, rdAddr = 1),
      Expected("BREAK", encImm15(0x0054, 0x0002), FuType.SYS, SYSOp.BREAK.litValue.toInt, rdAddr = 2),
      Expected(
        "RDCNTVL.W",
        enc3R(0x0000, 0x18, 0, rd),
        FuType.CSR,
        CSROp.RDCNTVL.litValue.toInt,
        rs2Addr = 0x18,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "RDCNTVH.W",
        enc3R(0x0000, 0x19, 0, rd),
        FuType.CSR,
        CSROp.RDCNTVH.litValue.toInt,
        rs2Addr = 0x19,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "RDCNTID.W",
        enc3R(0x0000, 0x18, rj, 0),
        FuType.CSR,
        CSROp.RDCNTID.litValue.toInt,
        rs1Addr = rj,
        rs2Addr = 0x18,
        regWen = true,
        rdAddr = rj
      ),

      // ---- 4.2 特权指令 (6) ----
      Expected(
        "CSRRD",
        encCSR(0x000c, 0, rd),
        FuType.CSR,
        CSROp.RD.litValue.toInt,
        rs2Addr = 0x0c,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "CSRWR",
        encCSR(0x000c, 1, rd),
        FuType.CSR,
        CSROp.WR.litValue.toInt,
        rs2En = true,
        rs1Addr = 1,
        rs2Addr = rd,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "CSRXCHG",
        encCSR(0x000c, rj, rd),
        FuType.CSR,
        CSROp.XCHG.litValue.toInt,
        rs1En = true,
        rs2En = true,
        rs1Addr = rj,
        rs2Addr = rd,
        regWen = true,
        rdAddr = rd
      ),
      Expected(
        "CACOP",
        enc2RI12(0x018, 0x008, rj, 8),
        FuType.SYS,
        SYSOp.CACOP.litValue.toInt,
        ImmType.SI12,
        src2IsImm = true,
        rs1En = true,
        rs1Addr = rj,
        rs2Addr = 0x08,
        rdAddr = 8
      ),
      Expected("ERTN", 0x06483800L, FuType.SYS, SYSOp.ERTN.litValue.toInt, rs2Addr = 0x0e),
      Expected("IDLE", encImm15(0x00c91, 0x0000), FuType.SYS, SYSOp.IDLE.litValue.toInt)
    )

    assert(cases.size == 62)

    simulate(new Decoder) { dut =>
      cases.foreach(check(dut, _))
    }
  }

  it should "handle r0 write suppression, NOP, JIRL ret, CSRXCHG rj boundary, and RDCNT overlap" in {
    simulate(new Decoder) { dut =>
      // NOP = andi r0, r0, 0 -> valid=true, regWen=false
      dut.io.in.inst.poke(0x03400000L.U(32.W))
      dut.io.out.instSupported.expect(true.B)
      dut.io.out.fuType.expect(FuType.ALU)
      dut.io.out.regWen.expect(false.B)
      dut.io.out.rdAddr.expect(0.U)

      // JIRL r0, r1, 0 (ret) -> valid=true, regWen=false
      dut.io.in.inst.poke(enc2RI16(0x13, 0, 1, 0).U(32.W))
      dut.io.out.instSupported.expect(true.B)
      dut.io.out.fuType.expect(FuType.BRU)
      dut.io.out.fuOp.expect(BRUOp.JIRL.asUInt)
      dut.io.out.rs1En.expect(true.B)
      dut.io.out.rs1Addr.expect(1.U)
      dut.io.out.regWen.expect(false.B)

      // SC.W r0, r5, 0 -> 写 r0 抑制，但仍读 rd=r0
      dut.io.in.inst.poke(enc2RI14(0x21, 0, 5, 0).U(32.W))
      dut.io.out.instSupported.expect(true.B)
      dut.io.out.rs2En.expect(true.B)
      dut.io.out.rs2Addr.expect(0.U)
      dut.io.out.regWen.expect(false.B)

      // CSR 指令遍历所有 rj = 0..31：0 -> CSRRD, 1 -> CSRWR, 2..31 -> CSRXCHG
      for (rj <- 0 until 32) {
        dut.io.in.inst.poke(encCSR(0x0, rj, 7).U(32.W))
        dut.io.out.instSupported.expect(true.B)
        dut.io.out.fuType.expect(FuType.CSR)
        if (rj == 0) {
          dut.io.out.fuOp.expect(CSROp.RD.asUInt)
          dut.io.out.rs1En.expect(false.B)
          dut.io.out.rs2En.expect(false.B)
        } else if (rj == 1) {
          dut.io.out.fuOp.expect(CSROp.WR.asUInt)
          dut.io.out.rs1En.expect(false.B)
          dut.io.out.rs2En.expect(true.B)
          dut.io.out.rs2Addr.expect(7.U)
        } else {
          dut.io.out.fuOp.expect(CSROp.XCHG.asUInt)
          dut.io.out.rs1En.expect(true.B)
          dut.io.out.rs1Addr.expect(rj.U)
          dut.io.out.rs2En.expect(true.B)
          dut.io.out.rs2Addr.expect(7.U)
        }
      }

      // RDCNTVL.W r0 / RDCNTID.W r0 重叠编码 0x00006000 -> 合法且不写寄存器
      dut.io.in.inst.poke(0x00006000L.U(32.W))
      dut.io.out.instSupported.expect(true.B)
      dut.io.out.fuType.expect(FuType.CSR)
      dut.io.out.rdAddr.expect(0.U)
      dut.io.out.regWen.expect(false.B)
    }
  }

  it should "reject illegal, floating-point, and TLB/MMU instructions" in {
    val illegalInsts = Seq(
      "all-zero"       -> 0x00000000L,
      "all-one"        -> 0xffffffffL,
      "FADD.S"         -> 0x01008000L,
      "FLD.S"          -> 0x2b000000L,
      "BCEQZ"          -> 0x48000000L,
      "TLBSRCH"        -> 0x06482800L,
      "TLBRD"          -> 0x06482c00L,
      "TLBWR"          -> 0x06483000L,
      "TLBFILL"        -> 0x06483400L,
      "INVTLB"         -> 0x06498000L,
      "ERTN-bad-rd"    -> 0x06483801L,
      "RDCNTVH-bad-rj" -> 0x00006421L,
      "RDCNT-both-nz"  -> 0x00006021L
    )

    simulate(new Decoder) { dut =>
      for ((name, inst) <- illegalInsts) {
        dut.io.in.inst.poke(inst.U(32.W))
        dut.io.out.instSupported.expect(false.B, s"$name (0x${inst.toHexString}) must be invalid")
        dut.io.out.regWen.expect(false.B, s"$name must not write register")
        dut.io.out.rs1En.expect(false.B, s"$name must not enable rs1")
        dut.io.out.rs2En.expect(false.B, s"$name must not enable rs2")
      }
    }
  }
}

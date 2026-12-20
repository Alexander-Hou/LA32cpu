import chisel3.RawModule
import circt.stage.ChiselStage
import core.RegFile
import core.fu.{ALU, BRU, Decoder, Divider, ImmGen, Multiplier}
import memory.MemCrossbar

// RTL 导出入口：统一配置面向 Xilinx Vivado 2019.2（XC7A200T）的 firtool 降级参数，
// 避免生成 Vivado 2019.2 不兼容的 SV-2012 语法（如 packed 二维数组、always 内联 automatic 局部变量、仿真随机化块）。
//
// 用法示例：
//   mill -i runMain Elaborate --module RegFile --target-dir build/verilog
//   mill -i runMain Elaborate --module RegFileNoReset --target-dir build/verilog
//   mill -i runMain Elaborate --module ALU --target-dir build/verilog
//   mill -i runMain Elaborate --module Decoder --target-dir build/verilog
//   mill -i runMain Elaborate --module ImmGen --target-dir build/verilog
//   mill -i runMain Elaborate --module Multiplier --target-dir build/verilog/Multiplier
//   mill -i runMain Elaborate --module Divider --target-dir build/verilog/Divider
//   mill -i runMain Elaborate --module BRU --target-dir build/verilog/BRU
//   mill -i runMain Elaborate --module MemCrossbar --target-dir build/verilog/MemCrossbar
object Elaborate extends App {
  private val vivado2019FirtoolOpts: Array[String] = Array(
    "-disable-all-randomization",
    "-strip-debug-info",
    "--lowering-options=disallowLocalVariables,disallowPackedArrays,disallowPortDeclSharing"
  )

  private def parseArgs(rawArgs: Array[String]): (String, Array[String]) = {
    var moduleName = "RegFile"
    val chiselArgs = scala.collection.mutable.ArrayBuffer.empty[String]

    var i = 0
    while (i < rawArgs.length) {
      if (rawArgs(i) == "--module" && i + 1 < rawArgs.length) {
        moduleName = rawArgs(i + 1)
        i += 2
      } else {
        chiselArgs += rawArgs(i)
        i += 1
      }
    }

    (moduleName, chiselArgs.toArray)
  }

  private val (moduleName, chiselArgs) = parseArgs(args)

  private val gen: () => RawModule = moduleName match {
    case "ALU"            => () => new ALU
    case "BRU"            => () => new BRU
    case "Decoder"        => () => new Decoder
    case "ImmGen"         => () => new ImmGen
    case "Multiplier"     => () => new Multiplier
    case "Divider"        => () => new Divider
    case "RegFile"        => () => new RegFile(readPorts = 2, writePorts = 1, resetRegs = true)
    case "RegFileNoReset" => () => new RegFile(readPorts = 2, writePorts = 1, resetRegs = false)
    case "RegFile4R2W"    => () => new RegFile(readPorts = 4, writePorts = 2, resetRegs = false)
    case "MemCrossbar"    => () => new MemCrossbar
    case other            =>
      throw new IllegalArgumentException(
        s"Unknown module '$other'. Supported: ALU, BRU, Decoder, ImmGen, Multiplier, Divider, RegFile, RegFileNoReset, RegFile4R2W, MemCrossbar"
      )
  }

  ChiselStage.emitSystemVerilogFile(
    gen(),
    args = chiselArgs,
    firtoolOpts = vivado2019FirtoolOpts
  )
}

BUILD_DIR = ./build
MODULE ?= RegFile

test:
	mill -i test

verilog:
	mkdir -p $(BUILD_DIR)/verilog/$(MODULE)
	mill -i runMain Elaborate --module $(MODULE) --target-dir $(BUILD_DIR)/verilog/$(MODULE)

help:
	mill -i runMain Elaborate --help

reformat:
	mill -i __.reformat

checkformat:
	mill -i __.checkFormat

bsp:
	mill -i mill.bsp.BSP/install

idea:
	mill -i mill.idea.GenIdea/idea

clean:
	-rm -rf $(BUILD_DIR)

.PHONY: test verilog help reformat checkformat bsp idea clean

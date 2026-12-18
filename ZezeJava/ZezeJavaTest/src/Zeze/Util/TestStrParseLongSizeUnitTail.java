package Zeze.Util;

import Zeze.Util.Str;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-53回归：Str.parseLongSize遇K/M/G/T/P/E单位字符即置scale并break loop，
 * 单位之后的字符从不检查——与前缀非法字符的fail-fast自相矛盾：
 * "1e3"（科学计数法意图1000）被解析为1×2^60≈1.15e18，"10Mx"、"1k2"等笔误
 * 静默按10M、1k接受，错误值直接决定内存分配与限幅行为（socket缓冲上限、
 * RocksDB cache尺寸等）且无告警。
 * 修复：单位后仅允许间隔符（\t空格_,，'）到串尾，其余抛NumberFormatException。
 */
@Fast
public class TestStrParseLongSizeUnitTail {

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.CsvSource({"1e3,1e", "10Mx,10M", "1k2,1k", "10MM,10M", "1G2K,1G", "64KB,64K"})
	public void testTrailingGarbageRejected(String input, String prefix) {
		var error = Assertions.assertThrows(NumberFormatException.class, () -> Str.parseLongSize(input));
		if (input.equals("64KB") || input.equals("10Mx"))
			Assertions.assertTrue(error.getMessage().contains("'" + prefix + "'"), error::getMessage);
	}

	@Test
	public void testValidSizesUnchanged() {
		Assertions.assertEquals(10L << 20, Str.parseLongSize("10M"));
		Assertions.assertEquals(1L << 10, Str.parseLongSize("1 k"));
		Assertions.assertEquals(1L << 10, Str.parseLongSize("1k"));
		Assertions.assertEquals(2L << 30, Str.parseLongSize("2G"));
		Assertions.assertEquals(10L << 10, Str.parseLongSize("1_0k"), "数字中的间隔符允许");
		Assertions.assertEquals(1L << 20, Str.parseLongSize("1M_"), "单位后的间隔符允许");
		Assertions.assertEquals(16L << 10, Str.parseLongSize(" 16K "), "首尾空白已trim");
		Assertions.assertEquals(Long.MAX_VALUE, Str.parseLongSize("max"));
		Assertions.assertEquals(-1, Str.parseLongSize(null));
	}
}

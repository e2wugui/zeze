package Zeze.Netty;

import Zeze.Netty.Mimes;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * NY2-F4回归：MIME扩展名匹配大小写敏感——键全小写，大写扩展名（Windows常见，如LOGO.PNG）
 * 命不中回text/plain。修复：查找前对扩展名lowercase(Locale.ROOT)归一化。
 */
@Fast
public class TestMimes {

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource({"PNG,image/png", "Png,image/png", "png,image/png", "HTML,text/html", "ZIP,application/zip"})
	public void testFromFileExtensionCaseInsensitive(String extension, String expected) {
		Assertions.assertEquals(expected, Mimes.fromFileExtension(extension));
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource({"LOGO.PNG,image/png", "dir/Pic.JPEG,image/jpeg", "noext,text/plain", "unknown.xyz,text/plain"})
	public void testFromFileNameCaseInsensitive(String path, String expected) {
		Assertions.assertEquals(expected, Mimes.fromFileName(path));
	}
}

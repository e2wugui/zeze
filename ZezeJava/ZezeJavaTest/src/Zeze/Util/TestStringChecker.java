package Zeze.Util;

import harness.Fast;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import Zeze.Util.StringChecker;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestStringChecker {
	@Test
	public void replacesDictionaryMatchesIncludingOverlaps() throws IOException {
		StringChecker c = new StringChecker();
		c.addNewLine("A");
		c.addNewLine("AB");
		c.addNewLine("CD");
		c.addNewLine("C");
		c.addNewLine("EF");
		c.addNewLine("FG");
		c.reload(null);
		Assertions.assertEquals("*", c.replace("A", '*'), "A");
		Assertions.assertEquals("B", c.replace("B", '*'), "B");
		Assertions.assertEquals("*", c.replace("C", '*'), "C");
		Assertions.assertEquals("D", c.replace("D", '*'), "D");
		Assertions.assertEquals("**", c.replace("AB", '*'), "AB");
		Assertions.assertEquals("**", c.replace("AC", '*'), "AC");
		Assertions.assertEquals("*D", c.replace("AD", '*'), "AD");
		Assertions.assertEquals("B*", c.replace("BC", '*'), "BC");
		Assertions.assertEquals("BD", c.replace("BD", '*'), "BD");
		Assertions.assertEquals("**", c.replace("CD", '*'), "CD");
		Assertions.assertEquals("***", c.replace("ABC", '*'), "ABC");
		Assertions.assertEquals("**D", c.replace("ABD", '*'), "ABD");
		Assertions.assertEquals("***", c.replace("ACD", '*'), "ACD");
		Assertions.assertEquals("B**", c.replace("BCD", '*'), "BCD");
		Assertions.assertEquals("****", c.replace("ABCD", '*'), "ABCD");
		Assertions.assertEquals("B*", c.replace("BA", '*'), "BA");
		Assertions.assertEquals("**", c.replace("CA", '*'), "CA");
		Assertions.assertEquals("D*", c.replace("DA", '*'), "DA");
		Assertions.assertEquals("*B", c.replace("CB", '*'), "CB");
		Assertions.assertEquals("DB", c.replace("DB", '*'), "DB");
		Assertions.assertEquals("D*", c.replace("DC", '*'), "DC");
		Assertions.assertEquals("*B*", c.replace("CBA", '*'), "CBA");
		Assertions.assertEquals("DB*", c.replace("DBA", '*'), "DBA");
		Assertions.assertEquals("***", c.replace("CDA", '*'), "CDA");
		Assertions.assertEquals("D*B", c.replace("DCB", '*'), "DCB");
		Assertions.assertEquals("D*B*", c.replace("DCBA", '*'), "DCBA");
		Assertions.assertEquals("***", c.replace("EFG", '*'), "EFG");
		Assertions.assertEquals("****", c.replace("AEFG", '*'), "AEFG");
	}

	public static void test2() throws IOException {
		StringChecker c = new StringChecker();
		System.out.println(c.reload("res/forbid_names.txt", StandardCharsets.UTF_8));
		String[] ss = {"trie树结构搭配AC自动机算法", "内存占用大概是txt的30倍大小...敏感词", "比使用JDK正则表达式的匹配替换快1000倍", "搭配AC自动机比普通trie树快10%...TEST..."};
		int h = 0;
		long t = System.nanoTime();
		for (int i = 0; i < 1000000; i++)
			h += c.replace(ss[i % ss.length], '*').hashCode();
		System.out.println(h + " " + (System.nanoTime() - t) / 1_000_000 + "ms");
	}

	public static void main(String[] args) throws Exception {
		test2();
	}
}

package Zeze.Util;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import Zeze.Util.StringChecker;
import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-75：addLine 词条长度上限（MAX_WORD_LENGTH=1024）。
 * calFail 按词条长度递归（每字符约3帧，栈深=词长），超长词条（词库文件被污染/误粘整段
 * 文本）会以 StackOverflowError 击穿 reload——实测4096字符在默认栈（512KB~1MB）已处
 * SOE 边缘（本测试首轮即复现），故上限取1024留足余量。
 * 断言：超长词条被拒（不计数、不进 trie）+ warn 日志；上限内词条与正常词不受影响。
 */
@Fast
public class TestStringCheckerWordLimit {

	/** 捕获型appender：仅挂到指定 logger，不替换配置，断言warn内容。 */
	private static final class CapturingAppender extends AbstractAppender {
		private final long ownerId = Thread.currentThread().threadId();
		private final List<String> messages = new CopyOnWriteArrayList<>();

		CapturingAppender() {
			super("WordLimitCapture", null, null, true, Property.EMPTY_ARRAY);
		}

		@Override
		public void append(LogEvent event) {
			if (event.getLevel() == Level.WARN && event.getThreadId() == ownerId)
				messages.add(event.getMessage().getFormattedMessage());
		}
	}

	@Test
	public void testOverlongWordRejectedWithWarn() throws IOException {
		var logger = (Logger)LogManager.getLogger(StringChecker.class);
		var appender = new CapturingAppender();
		appender.start();
		logger.addAppender(appender);
		try {
			for (int length : new int[]{1025, 5000}) {
				var c = new StringChecker();
				var rejected = "x".repeat(length);
				c.addNewLine(rejected);
				c.addNewLine("正常词");
				Assertions.assertEquals(1, c.reload(null));
				Assertions.assertFalse(c.contains(rejected), "rejected length=" + length);
				Assertions.assertTrue(c.contains("正常词"));
				Assertions.assertTrue(appender.messages.stream().anyMatch(
						m -> m.contains("word too long") && m.contains(Integer.toString(length))),
						"未收到超长词拒绝告警: " + appender.messages);
			}
		} finally {
			logger.removeAppender(appender);
			appender.stop();
		}
	}

	/** 边界：恰好1024字符的词条被接受；正常词的contains/replace行为不变。 */
	@Test
	public void testBoundaryAndNormalUnaffected() throws IOException {
		var c = new StringChecker();
		c.addNewLine("y".repeat(1024)); // 恰好上限：接受
		c.addNewLine("敏感词");
		Assertions.assertEquals(2, c.reload(null), "1024恰好上限不被拒");
		Assertions.assertTrue(c.contains("y".repeat(1024)));
		Assertions.assertEquals("a***b", c.replace("a敏感词b", '*'));
	}
}

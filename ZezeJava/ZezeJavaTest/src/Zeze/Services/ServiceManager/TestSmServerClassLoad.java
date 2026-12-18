package Zeze.Services.ServiceManager;

import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 独立 JVM 确保两种 Server 首次初始化，并隔离对全局日志配置的修改。 */
@Fast
@harness.ForkedJvm
public class TestSmServerClassLoad {
	@Test
	public void testClassLoadDoesNotTouchRootLogger() throws Exception {
		var ctx = (LoggerContext)LogManager.getContext(false);
		var root = ctx.getConfiguration().getRootLogger();
		var saved = root.getLevel();
		try {
			root.setLevel(Level.WARN);
			Class.forName("Zeze.Services.ServiceManagerServer");
			Assertions.assertEquals(Level.WARN, root.getLevel(), "ServiceManagerServer");
			Class.forName("Zeze.Services.ServiceManagerWithRaft");
			Assertions.assertEquals(Level.WARN, root.getLevel(), "仅类加载不得篡改root logger级别（FND4-64）");
		} finally {
			root.setLevel(saved);
		}
	}
}

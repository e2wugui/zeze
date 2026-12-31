package Zeze.Dbh2;

import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.TimeUnit;
import Zeze.Net.Connector;
import Zeze.Util.Task;
import harness.Extra;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Extra
public class TestCommitConnectTimeout {
	@Test
	@Timeout(10)
	void shortConnectBudgetIsNotRoundedUpToOneSecond() throws Exception {
		Task.tryInitThreadPool();
		var agent = new CommitAgent(true, 500);
		try {
			// 不启动连接，确保整个等待期间都不会就绪，也不依赖外部网络。
			var type = Class.forName("Zeze.Dbh2.CommitAgent$ManagedConnector");
			var constructor = type.getDeclaredConstructor(Connector.class);
			constructor.setAccessible(true);
			var entry = constructor.newInstance(new Connector("localhost", 1, false));
			var wait = CommitAgent.class.getDeclaredMethod("awaitReadySocket", type, String.class, int.class);
			wait.setAccessible(true);
			for (int budget : new int[]{500, 100}) {
				long start = System.nanoTime();
				var error = assertThrows(InvocationTargetException.class, () -> wait.invoke(agent, entry, "test", budget));
				long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
				assertTrue(error.getCause().getMessage().contains("connect timeout"));
				assertTrue(elapsed >= budget - 10 && elapsed < budget + 400, "elapsed ms=" + elapsed);
			}
		} finally {
			agent.stop();
		}
	}
}

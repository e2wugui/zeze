package Zeze.Net;

import java.util.concurrent.Future;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestServiceStatisticLifecycle {
	private static @Nullable Future<?> current(Service service) throws Exception {
		var perf = Service.class.getDeclaredField("servicePerf");
		perf.setAccessible(true);
		var log = perf.get(service);
		if (log == null)
			return null;
		var task = ServiceStatisticLog.class.getDeclaredField("statisticLogFuture");
		task.setAccessible(true);
		return (Future<?>)task.get(log);
	}

	@Test
	public void automaticTaskFollowsServiceUntilManualControl() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var name = getClass().getName();
		var previous = System.setProperty(name + ".stat", "60");
		try {
			var service = new Service(name);
			try {
				assertNull(current(service), "construction must not start periodic work");
				service.start();
				var first = current(service);
				assertNotNull(first);
				service.start();
				assertSame(first, current(service));
				service.stop();
				assertTrue(first.isCancelled());
				service.start();
				var second = current(service);
				assertNotNull(second);
				assertFalse(second.isDone());
				assertTrue(service.cancelStartStatisticLog());
				service.stop();
				service.start();
				assertNull(current(service));
				var manual = service.startStatisticLog(60);
				service.stop();
				assertFalse(manual.isDone());
			} finally {
				service.cancelStartStatisticLog();
				service.stop();
			}
		} finally {
			if (previous == null)
				System.clearProperty(name + ".stat");
			else
				System.setProperty(name + ".stat", previous);
		}
	}
}

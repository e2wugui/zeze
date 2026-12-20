package Zeze.Util;

import java.util.concurrent.atomic.AtomicInteger;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestAutoKeyAgent {
	@Test
	public void renewsAfterActualRangeIsConsumed() {
		var requests = new AtomicInteger();
		IAutoKeyAgent agent = (key, pool) -> {
			Assertions.assertEquals("orders", key.getName());
			Assertions.assertTrue(pool >= 2 && pool <= AutoKey.ALLOCATE_COUNT_MAX);
			key.setCurrentAndCount(100L * requests.incrementAndGet(), 2);
		};
		var key = agent.getAutoKey("orders");
		Assertions.assertSame(agent, key.getAgent());
		Assertions.assertEquals(0, requests.get());
		Assertions.assertEquals(100, key.next());
		Assertions.assertThrows(IllegalMonitorStateException.class, () -> key.setCurrentAndCount(100, 2));
		Assertions.assertEquals(101, key.next());
		Assertions.assertEquals(1, requests.get());
		Assertions.assertEquals(200, key.next());
		Assertions.assertEquals(2, requests.get());
	}
}

package Zeze.Transaction.Collections;

import Zeze.Transaction.LogRegistration;
import Zeze.Transaction.LogRegistry;
import dynamicred.Demo.Order;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** 跨包调用非公开 Bean 声明的公开注册方法。 */
@Fast
public class TestHandwrittenLogRegistration {
	private static final class LocalOrder extends Order {
		public static void registerLogs(LogRegistration batch) {
			if (batch.enter(LocalOrder.class))
				Order.registerLogs(batch);
		}
	}

	@Test
	public void includeBeanCollectsParentOfNonPublicSubclass() {
		LogRegistry.register(batch -> {
			batch.includeBean(LocalOrder.class);
			assertFalse(batch.enter(Order.class));
		});
	}
}

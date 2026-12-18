package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import harness.Fast;
import org.junit.jupiter.api.Test;
import java.lang.ref.WeakReference;
import java.lang.ref.ReferenceQueue;

import Zeze.Transaction.Lockey;
import Zeze.Transaction.Locks;
import Zeze.Transaction.TableKey;
import Zeze.Util.WeakHashSet;
import org.junit.jupiter.api.Assertions;

@Fast
@NullMarked
public class TestLock {

	private static WeakReference<demo.Module1.Key> addKey(WeakHashSet<demo.Module1.Key> keys,
	                                                     ReferenceQueue<demo.Module1.Key> queue) {
		var key = new demo.Module1.Key((short)1, "");
		Assertions.assertNull(keys.get(key));
		keys.add(key);
		Assertions.assertSame(key, keys.get(key));
		Assertions.assertSame(key, keys.get(new demo.Module1.Key((short)1, "")));
		return new WeakReference<>(key, queue);
	}

	@Test
	public void testWeakSetReleasesStoredKey() throws InterruptedException {
		var keys = new WeakHashSet<demo.Module1.Key>();
		var queue = new ReferenceQueue<demo.Module1.Key>();
		var stored = addKey(keys, queue);
		for (int i = 0; i < 10; ++i) {
			System.gc();
			if (queue.remove(200) == stored)
				break;
		}
		Assertions.assertTrue(stored.refersTo(null), "实际存入的键未回收");
		Assertions.assertNull(keys.get(new demo.Module1.Key((short)1, "")));
		Assertions.assertEquals(0, keys.size(), "同桶查询应移除失效条目");
	}

	@Test
	public void testEqualTableKeysShareLock() {
		var locks = new Locks();
		TableKey tk1 = new TableKey(1, 1);
		TableKey tk2 = new TableKey(1, 1);

		Lockey lock1 = new Lockey(tk1);
		Lockey lock2 = new Lockey(tk2);

		Assertions.assertEquals(lock1, lock2);

		Lockey lock1ref = locks.get(lock1);
		Assertions.assertSame(lock1, lock1ref); // first Get. self

		Lockey lock2ref = locks.get(lock2);
		Assertions.assertSame(lock1ref, lock2ref); // second Get. the exist

		TableKey tk3 = new TableKey(1, 2);
		Lockey lock3 = new Lockey(tk3);
		Lockey lock3ref = locks.get(lock3);
		Assertions.assertSame(lock3, lock3ref);
		Assertions.assertNotEquals(lock3ref, lock1);
	}
}

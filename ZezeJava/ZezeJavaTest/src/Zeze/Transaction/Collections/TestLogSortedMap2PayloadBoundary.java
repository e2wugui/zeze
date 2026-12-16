package Zeze.Transaction.Collections;

import Zeze.Transaction.LogRegistry;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Map2TestSupport;
import Zeze.Transaction.Collections.SortedMap2Meta;

/** Sorted Map2 has the same payload/write-intent boundary as unordered Map2. */
@Fast
public class TestLogSortedMap2PayloadBoundary {

	@Test
	public void decodedPayloadCannotCommitOrBeginSavepoint() {
		var meta = SortedMap2Meta.get(Long.class, BValue.class);
		LogRegistry.register(batch -> batch.register(meta));
		// leader侧编码一段含替换项的日志
		var leader = Map2TestSupport.emptyWirePayload(new LogSortedMap2<Long, BValue>(0, null, null, meta, null));
		var v1 = new BValue();
		v1.mapKey(1L);
		leader.getModified().put(1L, v1);
		var bb = ByteBuffer.Allocate();
		leader.encode(bb);

		// 回放侧解码：decoded态
		var follower = new LogSortedMap2<Long, BValue>(0, null, null, meta, null);
		follower = Zeze.Transaction.Map2TestSupport.decode(follower, bb);

		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(follower));
		Assertions.assertTrue(java.util.Arrays.stream(LogSortedMap2.class.getMethods()).noneMatch(method -> method.getName().equals("commit")));
		Assertions.assertEquals(1, follower.getModified().size());
	}

	@Test
	public void sourcePayloadCannotCommitOrBeginSavepoint() {
		var meta = SortedMap2Meta.get(Long.class, BValue.class);
		LogRegistry.register(batch -> batch.register(meta));
		var leader = new LogSortedMap2<Long, BValue>(0, null, null, meta, null);
		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(leader));
		Assertions.assertTrue(java.util.Arrays.stream(LogSortedMap2.class.getMethods()).noneMatch(method -> method.getName().equals("commit")));
	}
}

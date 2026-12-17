package Zeze.Transaction.Collections;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;

/** Sorted Map2 has the same payload/write-intent boundary as unordered Map2. */
@Fast
public class TestLogSortedMap2PayloadBoundary {

	@Test
	public void sourcePayloadCannotCommitOrBeginSavepoint() {
		var meta = SortedMap2Meta.get(Long.class, BValue.class);
		var leader = new LogSortedMap2<Long, BValue>(0, null, null, meta, null);
		var v1 = new BValue();
		v1.mapKey(1L);
		leader.getModified().put(1L, v1);
		var bb = ByteBuffer.Allocate();
		leader.encode(bb);

		var follower = new PSortedMap2<>(meta);
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertEquals(1, follower.size());
		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(leader));
		Assertions.assertTrue(java.util.Arrays.stream(LogSortedMap2.class.getMethods()).noneMatch(method -> method.getName().equals("commit")));
	}
}

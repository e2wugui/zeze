package Zeze.Transaction.Collections;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;

/** Canonical source Map2 payloads cannot be used as transaction write intents. */
@Fast
public class TestLogMap2PayloadBoundary {

	@Test
	public void sourcePayloadCannotCommitOrBeginSavepoint() {
		var meta = Map2Meta.get(Long.class, BValue.class);
		var leader = new LogMap2<Long, BValue>(0, null, meta, null);
		var v1 = new BValue();
		v1.mapKey(1L);
		leader.getModified().put(1L, v1);
		var bb = ByteBuffer.Allocate();
		leader.encode(bb);

		var follower = new PMap2<>(meta);
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertEquals(1, follower.size());
		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(leader));
		Assertions.assertTrue(java.util.Arrays.stream(LogMap2.class.getMethods()).noneMatch(method -> method.getName().equals("commit")));
	}
}

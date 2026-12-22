package Zeze.Transaction.Collections;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;

/** Canonical source Map2 payloads cannot be used as transaction write intents. */
@Fast
public class TestMap2ChangePayloadBoundary {

	@Test
	public void sourcePayloadCannotCommitOrBeginSavepoint() {
		var meta = Map2Meta.get(Long.class, BValue.class);
		var values = new java.util.HashMap<Long, BValue>();
		var leader = new Map2Change<Long, BValue>(0, null, meta, values);
		var v1 = new BValue();
		v1.mapKey(1L);
		v1.setInt_1(73);
		values.put(1L, v1);
		var bb = ByteBuffer.Allocate();
		leader.encode(bb);

		var follower = new PMap2<>(meta);
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertEquals(1, follower.size());
		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(leader));
		Assertions.assertEquals(73, java.util.Objects.requireNonNull(follower.get(1L)).getInt_1());
		for (String name : new String[]{"commit", "beginSavepoint"})
			Assertions.assertThrows(NoSuchMethodException.class, () -> leader.getClass().getMethod(name), name);
	}
}

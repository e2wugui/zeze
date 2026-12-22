package Zeze.Transaction.Collections;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;

/** Sorted Map2 has the same payload/write-intent boundary as unordered Map2. */
@Fast
public class TestSortedMap2ChangePayloadBoundary {

	@Test
	public void sourcePayloadCannotCommitOrBeginSavepoint() {
		var meta = SortedMap2Meta.get(Long.class, BValue.class);
		var values = new java.util.HashMap<Long, BValue>();
		var leader = new SortedMap2Change<Long, BValue>(0, null, null, meta, values);
		var v1 = new BValue();
		v1.mapKey(1L);
		v1.setInt_1(73);
		values.put(1L, v1);
		var bb = ByteBuffer.Allocate();
		leader.encode(bb);

		var follower = new PSortedMap2<>(meta);
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertEquals(1, follower.size());
		Assertions.assertFalse(Zeze.Transaction.TransactionLog.class.isInstance(leader));
		Assertions.assertEquals(73, java.util.Objects.requireNonNull(follower.get(1L)).getInt_1());
		for (String name : new String[]{"commit", "beginSavepoint"})
			Assertions.assertThrows(NoSuchMethodException.class, () -> leader.getClass().getMethod(name), name);
	}
}

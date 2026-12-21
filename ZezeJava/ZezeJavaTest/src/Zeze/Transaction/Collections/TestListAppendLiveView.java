package Zeze.Transaction.Collections;

import java.util.AbstractCollection;
import java.util.Iterator;
import java.util.List;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.ChangeCaptureMode;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestListAppendLiveView {
	@Test
	public void replaysOnlyTheAppendedScalarValues() {
		var meta = List1Meta.get(Integer.class);
		var source = new PList1<>(meta);
		source.add(1);
		var follower = source.copy();
		var delta = appendLiveView(source);

		var bb = ByteBuffer.Allocate();
		source.createChange(delta).encode(bb);
		follower.applyDelta(bb);
		assertEquals(List.of(1, 1), source);
		assertEquals(source, follower);
		assertTrue(bb.isEmpty());
	}

	@Test
	public void replaysOnlyTheAppendedBeanValues() {
		var source = new PList2<>(BValue.class);
		var follower = new PList2<>(BValue.class);
		var value = new BValue();
		value.setInt_1(7);
		source.add(value);
		follower.add(value.copy());
		var delta = appendLiveView(source);

		var payload = (List2Change<BValue>)source.createChange(delta);
		var bb = ByteBuffer.Allocate();
		payload.encode(bb);
		follower.applyDelta(bb);
		assertEquals(List.of(7, 7), source.stream().map(BValue::getInt_1).toList());
		assertEquals(List.of(7, 7), follower.stream().map(BValue::getInt_1).toList());
		assertTrue(bb.isEmpty());
	}

	@SuppressWarnings("unchecked")
	private static <V> ListTxnLog<V> appendLiveView(PList<V> source) {
		var delta = (ListTxnLog<V>)source.createLog(ChangeCaptureMode.DELTA);
		var view = new AbstractCollection<V>() {
			@Override
			public Iterator<V> iterator() {
				return delta.getValue().iterator();
			}

			@Override
			public int size() {
				return delta.getValue().size();
			}
		};
		assertTrue(delta.addAll(view));
		delta.commit();
		return delta;
	}
}

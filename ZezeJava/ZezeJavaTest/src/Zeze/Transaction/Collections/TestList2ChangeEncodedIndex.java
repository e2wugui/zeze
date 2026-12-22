package Zeze.Transaction.Collections;

import java.util.List;

import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.ChangeTestSupport;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Map2TestSupport;
import Zeze.Transaction.Savepoint;

/** 收集结束时按元素身份解析下标，丢弃陈旧引用，重复引用取首个下标。 */
@Fast
public class TestList2ChangeEncodedIndex {
	private static int indexOf(List2Change<?> log, BeanChange expected) {
		var result = new java.util.concurrent.atomic.AtomicInteger(-1);
		log.forEachChanged((child, index) -> {
			if (child == expected)
				result.set(index);
		});
		return result.get();
	}


	private static List2Change<BValue> newLog(List<BValue> finalList) {
		var list = new PList2<BValue>(BValue.class);
		list.addAll(finalList);
		return (List2Change<BValue>)list.createChange(null);
	}

	private static void assertReplay(List2Change<BValue> log, int... expected) {
		var follower = new PList2<BValue>(BValue.class);
		for (int ignored : expected)
			follower.add(new BValue());
		Map2TestSupport.apply(follower, log);
		Assertions.assertEquals(expected.length, follower.size());
		for (int i = 0; i < expected.length; i++)
			Assertions.assertEquals(expected[i], follower.get(i).getInt_1(), "index " + i);
	}

	@Test
	public void testChangedIndexByIdentity() {
		var a = new BValue();
		var b = new BValue();
		var c = new BValue();
		var log = newLog(List.of(a, b, c));
		var vlogB = new BeanChange(0, b);
		ChangeTestSupport.addField(vlogB, Map2TestSupport.intLog(1, 17));
		log.addChild(log.getSource(), vlogB);
		log.finishCollect();
		assertReplay(log, 0, 17, 0);

		Assertions.assertEquals(1, log.getChangedCount());
		Assertions.assertEquals(1, indexOf(log, vlogB), "按身份定位到下标1");
	}

	@Test
	public void testRepeatedChildRetainsAllFieldChanges() {
		var value = new BValue();
		var log = newLog(List.of(value));
		var source = log.getSource();
		Assertions.assertNotNull(source);
		var child = new BeanChange(0, value);
		ChangeTestSupport.addField(child, Map2TestSupport.intLog(1, 7));
		Assertions.assertTrue(log.addChild(source, child));
		ChangeTestSupport.addField(child, Map2TestSupport.longLog(2, 11));
		Assertions.assertFalse(log.addChild(source, child));
		log.finishCollect();
		var encoded = ByteBuffer.Allocate();
		log.encode(encoded);
		var follower = new PList2<BValue>(BValue.class);
		follower.add(new BValue());
		follower.applyDelta(encoded);
		Assertions.assertTrue(encoded.isEmpty());
		Assertions.assertEquals(7, follower.get(0).getInt_1());
		Assertions.assertEquals(11, follower.get(0).getLong2());
	}

	@Test
	public void testDuplicateElementKeepsFirstIndex() {
		var a = new BValue();
		var other = new BValue();
		var log = newLog(List.of(a, other, a)); // 同一引用出现两次
		var vlogA = new BeanChange(0, a);
		ChangeTestSupport.addField(vlogA, Map2TestSupport.intLog(1, 17));
		log.addChild(log.getSource(), vlogA);
		log.finishCollect();
		assertReplay(log, 17, 0, 0);

		Assertions.assertEquals(0, indexOf(log, vlogA),
			"重复元素取首个出现位置（对齐原线性扫break语义）");
	}

	@Test
	public void equalChangesRemainDistinctAndStaleEntriesAreDiscarded() {
		class EqualChange extends BeanChange {
			EqualChange(BValue source) {
				super(0, source);
			}

			@Override
			public boolean equals(Object other) {
				return other instanceof EqualChange;
			}

			@Override
			public int hashCode() {
				return 1;
			}
		}
		var a = new BValue();
		var b = new BValue();
		var log = newLog(List.of(a, a, b, new BValue()));
		var first = new EqualChange(a);
		var last = new EqualChange(b);
		ChangeTestSupport.addField(first, Map2TestSupport.intLog(1, 3));
		ChangeTestSupport.addField(last, Map2TestSupport.intLog(1, 5));
		var source = java.util.Objects.requireNonNull(log.getSource());
		Assertions.assertTrue(log.addChild(source, last));
		Assertions.assertTrue(log.addChild(source, new EqualChange(new BValue())));
		Assertions.assertTrue(log.addChild(source, first));
		log.finishCollect();
		Assertions.assertEquals(2, log.getChangedCount());
		Assertions.assertEquals(0, indexOf(log, first));
		Assertions.assertEquals(2, indexOf(log, last));
		assertReplay(log, 3, 0, 5, 0);
	}

	@Test
	public void testDeadBeanEntryRemoved() {
		var a = new BValue();
		var dead = new BValue(); // 不在最终列表
		var log = newLog(List.of(a));
		var vlogDead = new BeanChange(0, dead);
		ChangeTestSupport.addField(vlogDead, Map2TestSupport.intLog(1, 17));
		log.addChild(log.getSource(), vlogDead);
		log.finishCollect();
		assertReplay(log, 0);

		Assertions.assertEquals(0, log.getChangedCount(), "身份不在最终列表的changed条目必须剔除");
	}

	@Test
	public void testNullAndDifferentBeanTypeAreRemoved() {
		var log = newLog(List.of(new BValue()));
		log.addChild(log.getSource(), new BeanChange(0, null));
		log.addChild(log.getSource(), new BeanChange(0, new EmptyBean()));
		log.finishCollect();

		assertReplay(log, 0);

		Assertions.assertTrue(log.getChangedCount() == 0);
	}

	@Test
	public void testAddedBeanChangeIsCarriedByStructuralOperation() {
		var list = new PList2<BValue>(BValue.class);
		var added = new BValue();
		var delta = new TrackedBeanListTxnLog<BValue>(list, list.getList());
		delta.add(added);
		delta.commit();
		var log = (List2Change<BValue>)list.createChange(delta);
		log.addChild(log.getSource(), new BeanChange(0, added));
		log.finishCollect();

		var bb = ByteBuffer.Allocate();
		log.encode(bb);

		Assertions.assertTrue(log.getChangedCount() == 0);
		Assertions.assertEquals(0x24, bb.ReadByte()); // operations
		Assertions.assertEquals(0x16, bb.ReadByte()); // LIST<BEAN>(1)
		Assertions.assertEquals(0x10, bb.ReadByte()); // addIndex
		Assertions.assertEquals(0, bb.ReadInt());
		Assertions.assertEquals(0x36, bb.ReadByte()); // value
		new BValue().decode(bb);
		Assertions.assertEquals(0, bb.ReadByte());
		Assertions.assertEquals(0, bb.ReadByte());
		Assertions.assertTrue(bb.isEmpty());
	}

	@Test
	public void testEmptyListDeltaOmitsBothSections() {
		var log = newLog(List.of(new BValue()));
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		Assertions.assertArrayEquals(new byte[]{0}, bb.Copy());
	}

	private static TrackedBeanListTxnLog<BValue> nestedClear(BValue stale, BValue... subsequent) {
		var list = new PList2<BValue>(BValue.class);
		Map2TestSupport.attach(list);
		var delta = new TrackedBeanListTxnLog<BValue>(list, list.getList());
		delta.add(stale);
		var savepoint = new Savepoint();
		savepoint.putLog(delta);
		var nested = delta.beginSavepoint();
		nested.clear();
		for (var bean : subsequent)
			nested.add(bean);
		nested.endSavepoint(savepoint);
		return delta;
	}

	@Test
	public void testNestedClearDropsParentAddedIdentities() {
		var delta = nestedClear(new BValue());
		var added = delta.addedIdentities();
		Assertions.assertTrue(added == null || added.isEmpty(),
			"子保存点CLEAR后不得保留父保存点的新增身份");
		Assertions.assertEquals(1, delta.getOperations().size());
		Assertions.assertEquals(ListOp.OP_CLEAR, delta.getOperations().getFirst().op);
	}

	@Test
	public void testNestedClearKeepsOnlySubsequentAddedIdentities() {
		var stale = new BValue();
		var surviving = new BValue();
		var delta = nestedClear(stale, surviving);
		var added = delta.addedIdentities();
		Assertions.assertNotNull(added);
		Assertions.assertFalse(added.contains(stale), "CLEAR前新增身份不得残留");
		Assertions.assertTrue(added.contains(surviving), "CLEAR后新增身份必须保留");
		Assertions.assertEquals(1, added.size());
		Assertions.assertEquals(2, delta.getOperations().size());
		Assertions.assertEquals(ListOp.OP_CLEAR, delta.getOperations().get(0).op);
		Assertions.assertEquals(ListOp.OP_ADD, delta.getOperations().get(1).op);
		Assertions.assertSame(surviving, delta.getOperations().get(1).value);
	}
}

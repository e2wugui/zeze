package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.LogOne;
import Zeze.Transaction.Collections.SortedMap2Change;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FND8-29回归：map2/dynamic 值日志缺身份校验。
 * put覆盖（或setBean换bean）不解除旧bean归属：旧bean仍managed、mapKey不清，
 * 用户持有陈旧引用继续修改是合法调用序列；旧实现只有 key 级过滤
 * （replaced/removed/存在性），仍可能放行错误的值身份，
 * follower 侧被应用到覆盖后的新值上，主从静默分歧。
 * 修复：收集阶段要求 child.getSource()==source.map.get(k)（Map2Change/SortedMap2Change），
 * LogDynamic.addChild 要求 beanChange.getSource()==当前内部bean。
 * 对照组：List2Change 历来就有身份过滤（v==bean 逐位搜索），本修复对齐家族语义。
 * <p>
 * 纯单元：不起应用/网络，为 Map2 构造合法源关系并真实 collect 陈旧字段日志，
 * Dynamic 同样经 addChild 收集，再走 encode→applyDelta
 * 全路径断言。修复前 changedWithKey 携带陈旧日志、follower 的当前值被污染。
 */
@Fast
public class TestStaleBeanChangedFilter {
	// varId=2 是 BValue.long2；伪造"更早事务装入的bean的字段日志"。
	private static BeanChange newBeanChange(BValue bean, long long2) {
		var beanChange = new BeanChange(0, bean);
		var varLog = Map2TestSupport.longLog(2, long2);
		ChangeTestSupport.addField(beanChange, varLog);
		return beanChange;
	}

	private static ByteBuffer encodeThenWrap(Change log) {
		var bb = ByteBuffer.Allocate(256);
		log.encode(bb);
		return ByteBuffer.Wrap(bb.Bytes, bb.ReadIndex, bb.size());
	}

	private static <M extends Bean & java.util.Map<String, BValue>> void assertFollower(
			M follower, Change stale, Change live) {
		var value = new BValue();
		follower.put("k", value);
		Map2TestSupport.apply(follower, stale);
		assertSame(value, follower.get("k"));
		assertEquals(0, value.getLong2(), "陈旧引用不得污染当前值");
		Map2TestSupport.apply(follower, live);
		assertSame(value, follower.get("k"));
		assertEquals(7, value.getLong2());
	}

	@Test
	public void testMap2StaleChangeFiltered() {
		// master侧：put覆盖后 map.get("k")==current，stale是被顶替的旧bean。
		var stale = new BValue();
		stale.mapKey("k");
		var current = new BValue();
		var map = new PMap2<String, BValue>(String.class, BValue.class);
		map.put("k", current);
		@SuppressWarnings("unchecked")
		var log = (Map2Change<String, BValue>)Map2TestSupport.collect(map, newBeanChange(stale, 9));

		assertTrue(ChangeFixture.changedSnapshot(log).isEmpty(), "陈旧引用的changed必须被身份校验过滤");
		@SuppressWarnings("unchecked")
		var live = (Map2Change<String, BValue>)Map2TestSupport.collect(map, newBeanChange(current, 7));
		assertTrue(ChangeFixture.changedSnapshot(live).containsKey("k"), "当前值的changed不得误杀");
		assertFollower(new PMap2<>(String.class, BValue.class), log, live);
	}

	@Test
	public void testSortedMap2StaleChangeFiltered() {
		var stale = new BValue();
		stale.mapKey("k");
		var current = new BValue();
		var map = new PSortedMap2<String, BValue>(String.class, BValue.class);
		map.put("k", current);
		@SuppressWarnings("unchecked")
		var log = (SortedMap2Change<String, BValue>)Map2TestSupport.collect(map, newBeanChange(stale, 9));

		assertTrue(ChangeFixture.changedSnapshot(log).isEmpty(), "陈旧引用的changed必须被身份校验过滤");
		@SuppressWarnings("unchecked")
		var live = (SortedMap2Change<String, BValue>)Map2TestSupport.collect(map, newBeanChange(current, 7));
		assertTrue(ChangeFixture.changedSnapshot(live).containsKey("k"), "当前值的changed不得误杀");
		assertFollower(new PSortedMap2<>(String.class, BValue.class), log, live);
	}

	private static final class TestDynamic14 extends DynamicBean {
		TestDynamic14() {
			super(14);
		}

		private TestDynamic14(Bean value) {
			super(14, value);
		}

		@Override
		public long toTypeId(Bean bean) {
			return 1;
		}

		@Override
		public Bean toBean(long typeId) {
			return new BValue();
		}

		@Override
		protected TestDynamic14 createCopy(Bean value) {
			return new TestDynamic14(value);
		}
	}

	@Test
	public void testLogDynamicStaleBeanChangeFiltered() {
		var parent = new BValue();
		var dyn = new TestDynamic14();
		// encode 需要parent链：手工搭managed状态（TestCollOneApplyDelta 的桩Record范式）。
		dyn.initRootInfo(new Record.RootInfo(newStubRecord(), new TableKey(1, "StaleBeanDynamic")), parent);

		var staleInner = new BValue(); // 更早事务 setBean 装入的旧内部bean
		var currentInner = new BValue(); // 本事务前 setBean 替换上的新内部bean
		dyn.bean = currentInner;
		var log = new LogDynamic(dyn, 14, dyn); // 本事务未 setBean：value==null，beanChange 分支
		ChangeTestSupport.attach(log, dyn, newBeanChange(staleInner, 9)); // txn3：陈旧引用的修改被collect
		assertNull(log.beanChange, "陈旧内部bean的字段日志必须在收集阶段过滤");

		var followerInner = new BValue();
		var followerDyn = new TestDynamic14();
		followerDyn.bean = followerInner;
		followerDyn.applyDelta(encodeThenWrap(log));
		assertEquals(0, followerInner.getLong2(), "follower当前内部bean不得被陈旧字段日志污染");

		// 正控：当前内部bean自身的beanChange保留并正常应用。
		var live = new LogDynamic(dyn, 14, dyn);
		ChangeTestSupport.attach(live, dyn, newBeanChange(currentInner, 7));
		assertNotNull(live.beanChange, "当前内部bean的beanChange不得误杀");
		followerDyn.applyDelta(encodeThenWrap(live));
		assertEquals(7, followerInner.getLong2());
	}

	@Test
	public void testLogOneStaleBeanChangeFiltered() {
		var parent = new BValue();
		var staleInner = new BValue(); // 更早事务 setValue 替换掉的旧值
		var currentInner = new BValue(); // 当前受管值
		var collOne = new CollOne<>(currentInner, BValue::new);
		collOne.initRootInfo(new Record.RootInfo(newStubRecord(), new TableKey(1, "StaleBeanCollOne")), parent);

		// 仅修改陈旧引用：createChange(null) 产生增量节点，addChild 必须过滤非当前实例。
		@SuppressWarnings("unchecked")
		var log = (LogOne<BValue>)collOne.createChange(null);
		assertTrue(ChangeTestSupport.attach(log, collOne, newBeanChange(staleInner, 9)));

		var followerInner = new BValue();
		var followerCollOne = new CollOne<>(followerInner, BValue::new);
		followerCollOne.applyDelta(encodeThenWrap(log));
		assertSame(followerInner, followerCollOne.getValue(), "陈旧增量不得替换follower当前bean");
		assertEquals(0, followerInner.getLong2(), "follower当前内部bean不得被陈旧字段日志污染");

		// 正控（且同节点先遇陈旧引用后遇当前引用）：陈旧引用不得占坑，当前内部bean的beanChange必须保留并原位应用。
		assertTrue(ChangeTestSupport.attach(log, collOne, newBeanChange(currentInner, 7)));
		followerCollOne.applyDelta(encodeThenWrap(log));
		assertSame(followerInner, followerCollOne.getValue(), "原位增量应保持follower当前bean身份");
		assertEquals(7, followerInner.getLong2());
	}

	private static Record newStubRecord() {
		return new Record(null) {
			@Override
			public Table getTable() {
				throw new UnsupportedOperationException();
			}

			@Override
			public Object getObjectKey() {
				throw new UnsupportedOperationException();
			}

			@Override
			public void setDirty() {
			}

			@Override
			public IGlobalAgent.AcquireResult acquire(int state, boolean fresh, boolean noWait) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void commit(RecordAccessed accessed) {
			}
		};
	}
}

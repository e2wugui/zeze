package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import harness.Fast;
import org.junit.jupiter.api.Test;

/** Public canonical-node and mutable-map behavior, independent of cache storage layout. */
@Fast
public class TestChangesBeanCache {
	private static final class Child extends Bean {
		Child() {
			super(1);
		}

		@Override
		public void encode(Zeze.Serialize.ByteBuffer bb) {
			bb.WriteByte(0);
		}

		@Override
		public void decode(Zeze.Serialize.IByteBuffer bb) {
			bb.SkipUnknownField(Zeze.Serialize.ByteBuffer.BEAN);
		}
	}

	private static final class CacheBean extends EmptyBean {
		private int creations;

		@Override
		public BeanChange createChange(@org.jspecify.annotations.Nullable TransactionLog finalLog) {
			++creations;
			return new BeanChange(0, this);
		}
	}

	@Test
	public void collectReachesRootThroughDeepParentChain() {
		var top = new Child();
		Map2TestSupport.attach(top);
		var changes = Map2TestSupport.changes(top, new Savepoint());
		var leaf = top;
		for (int i = 0; i < 10_000; ++i) {
			var child = new Child();
			child.initRootInfo(top.rootInfo, leaf);
			leaf = child;
		}
		var log = Map2TestSupport.intLog(leaf, 1, 7);
		changes.collect(log);

		var nodes = changes.getOrCreateBeanChanges();
		assertEquals(10_002, nodes.size()); // 包括 attach 创建的根节点。
		var change = nodes.get(requireNonNull(top.parent()).objectId());
		for (int i = 1; i < nodes.size(); ++i)
			change = assertInstanceOf(BeanChange.class, change.getVariableChange(1));
		assertSame(log, change.getVariableChange(1));
	}

	@Test
	public void everyRequestedNodeRemainsCanonicalBeforeAndAfterPublicMapExposure() {
		for (int count : new int[]{0, 1, 2, 3, 8}) {
			var changes = Map2TestSupport.changes();
			var beans = new CacheBean[count];
			var nodes = new BeanChange[count];
			for (int i = 0; i < count; ++i) {
				beans[i] = new CacheBean();
				nodes[i] = changes.getOrCreateBeanChange(beans[i]);
			}
			for (int i = count - 1; i >= 0; --i) {
				assertSame(nodes[i], changes.getOrCreateBeanChange(beans[i]));
				assertEquals(1, beans[i].creations);
			}
			var exposed = changes.getOrCreateBeanChanges();
			assertEquals(count, exposed.size());
			assertSame(exposed, changes.getOrCreateBeanChanges());
			for (int i = 0; i < count; ++i) {
				assertSame(nodes[i], exposed.get(beans[i].objectId()));
				assertSame(nodes[i], changes.getOrCreateBeanChange(beans[i]));
				assertEquals(1, beans[i].creations);
			}
		}
	}

	@Test
	public void exposingAnEmptyMapKeepsTheSamePublicMapForAllLaterNodes() {
		var changes = Map2TestSupport.changes();
		var exposed = changes.getOrCreateBeanChanges();
		assertEquals(0, exposed.size());
		var beans = new CacheBean[8];
		var nodes = new BeanChange[8];
		for (int i = 0; i < beans.length; ++i) {
			beans[i] = new CacheBean();
			nodes[i] = changes.getOrCreateBeanChange(beans[i]);
			assertSame(exposed, changes.getOrCreateBeanChanges());
			assertEquals(i + 1, exposed.size());
			for (int prior = 0; prior <= i; ++prior)
				assertSame(nodes[prior], exposed.get(beans[prior].objectId()));
		}
	}

	@Test
	public void externalPutRemoveAndClearRemainAuthoritative() {
		var changes = Map2TestSupport.changes();
		var first = new CacheBean();
		var second = new CacheBean();
		changes.getOrCreateBeanChange(first);
		var oldSecond = changes.getOrCreateBeanChange(second);
		var exposed = changes.getOrCreateBeanChanges();
		var replacement = new BeanChange(0, first);
		exposed.put(first.objectId(), replacement);
		assertSame(replacement, changes.getOrCreateBeanChange(first));
		assertEquals(1, first.creations);
		assertSame(oldSecond, exposed.remove(second.objectId()));
		var newSecond = changes.getOrCreateBeanChange(second);
		assertNotSame(oldSecond, newSecond);
		assertEquals(2, second.creations);
		assertSame(newSecond, exposed.get(second.objectId()));
		var injectedBean = new CacheBean();
		var injectedNode = new BeanChange(0, injectedBean);
		exposed.put(injectedBean.objectId(), injectedNode);
		assertSame(injectedNode, changes.getOrCreateBeanChange(injectedBean));
		assertEquals(0, injectedBean.creations);
		exposed.clear();
		assertEquals(0, changes.getOrCreateBeanChanges().size());
		assertNotSame(replacement, changes.getOrCreateBeanChange(first));
		assertNotSame(newSecond, changes.getOrCreateBeanChange(second));
		assertEquals(2, first.creations);
		assertEquals(3, second.creations);
		assertEquals(2, exposed.size());
		assertNull(exposed.get(injectedBean.objectId()));
		assertSame(exposed, changes.getOrCreateBeanChanges());
	}
}

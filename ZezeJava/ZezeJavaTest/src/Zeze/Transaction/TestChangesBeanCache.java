package Zeze.Transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import Zeze.Serialize.IByteBuffer;
import demo.Module1.BSimple;
import harness.Fast;
import org.junit.jupiter.api.Test;

/** Public canonical-node and mutable-map behavior, independent of cache storage layout. */
@Fast
public class TestChangesBeanCache {
	private static final class CacheBean extends EmptyBean {
		private int creations;

		@Override
		public BeanChange createChange(@org.jspecify.annotations.Nullable TransactionLog finalLog) {
			++creations;
			return new BeanChange(this);
		}
	}

	private static final class ChainBean extends EmptyBean {
		@Override
		protected int childVariableId(Bean child) {
			return 1;
		}
	}

	private static final class Pair extends EmptyBean {
		final BSimple left = new BSimple();
		final BSimple right = new BSimple();

		@Override
		protected void initChildrenRootInfo(Record.RootInfo root) {
			left.initRootInfo(root, this);
			right.initRootInfo(root, this);
		}

		@Override
		protected int childVariableId(Bean child) {
			if (child == left)
				return 2;
			if (child == right)
				return 7;
			return super.childVariableId(child);
		}

		@Override
		protected boolean applyDeltaField(int id, int tag, IByteBuffer bb) {
			if (id != 2 && id != 7)
				return super.applyDeltaField(id, tag, bb);
			(id == 2 ? left : right).applyDelta(tag, bb);
			return true;
		}
	}

	@Test
	public void equalSiblingsReplayByIdentityInEitherCollectionOrder() {
		for (boolean reverse : new boolean[]{false, true}) {
			var pair = new Pair();
			Map2TestSupport.attachRoot(pair);
			var changes = Map2TestSupport.changes(pair, new Savepoint());
			var left = Map2TestSupport.intLog(pair.left, 1, 11);
			var right = Map2TestSupport.intLog(pair.right, 1, 22);
			changes.collect(reverse ? right : left);
			changes.collect(reverse ? left : right);
			var root = changes.getOrCreateBeanChange(pair);
			assertEquals(2, root.getVariableCount());
			var target = new Pair();
			Map2TestSupport.apply(target, root);
			assertEquals(11, target.left.getInt_1());
			assertEquals(22, target.right.getInt_1());
		}
	}

	@Test
	public void rejectMissingOutOfRangeAndConflictingFieldIds() {
		var owner = new EmptyBean();
		var change = new BeanChange(owner);
		assertThrows(IllegalStateException.class, () -> change.addChild(owner, new BeanChange(new EmptyBean())));
		assertThrows(IllegalStateException.class, () -> change.addChild(owner,
				Map2TestSupport.intLog(Bean.MAX_VARIABLE_ID + 1, 0)));
		var first = Map2TestSupport.intLog(1, 1);
		change.addChild(owner, first);
		change.addChild(owner, first);
		assertThrows(IllegalStateException.class, () -> change.addChild(owner, Map2TestSupport.intLog(1, 2)));
		assertSame(first, change.getVariableChange(1));
	}

	@Test
	public void collectReachesRootThroughDeepParentChain() {
		var top = new ChainBean();
		Map2TestSupport.attachRoot(top);
		var changes = Map2TestSupport.changes(top, new Savepoint());
		var leaf = top;
		for (int i = 0; i < 10_000; ++i) {
			var child = new ChainBean();
			child.initRootInfo(top.rootInfo, leaf);
			leaf = child;
		}
		var log = Map2TestSupport.intLog(leaf, 1, 7);
		changes.collect(log);

		var nodes = changes.getOrCreateBeanChanges();
		assertEquals(10_001, nodes.size());
		var change = nodes.get(top.objectId());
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
		var replacement = new BeanChange(first);
		exposed.put(first.objectId(), replacement);
		assertSame(replacement, changes.getOrCreateBeanChange(first));
		assertEquals(1, first.creations);
		assertSame(oldSecond, exposed.remove(second.objectId()));
		var newSecond = changes.getOrCreateBeanChange(second);
		assertNotSame(oldSecond, newSecond);
		assertEquals(2, second.creations);
		assertSame(newSecond, exposed.get(second.objectId()));
		var injectedBean = new CacheBean();
		var injectedNode = new BeanChange(injectedBean);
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

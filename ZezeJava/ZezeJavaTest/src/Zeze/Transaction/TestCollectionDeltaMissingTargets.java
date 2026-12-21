package Zeze.Transaction;

import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import Zeze.Builtin.Provider.BLoad;
import Zeze.Transaction.Collections.BeanChange;
import Zeze.Transaction.Collections.List2Change;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Util.OutInt;

@Fast
public class TestCollectionDeltaMissingTargets {
	@Test
	public void testListOutOfBoundsChangedThrows() {
		// 纯单元：unmanaged容器直接构造，不需要应用环境。
		var plist = new PList2<>(BLoad.class);
		var first = new BLoad();
		var second = new BLoad();
		first.setOnline(11);
		second.setOnline(22);
		plist.add(first);
		plist.add(second);
		assertEquals(2, plist.size());

		// 回放时若编辑下标越界，应抛出异常并保持列表原状。
		@SuppressWarnings("unchecked")
		var oobChange = (List2Change<BLoad>)plist.createChange(null);
		oobChange.getChanged().put(new BeanChange(0, null), new OutInt(plist.size())); // ==size，越上界
		var oob = Map2TestSupport.encode(oobChange);
		assertThrows(IndexOutOfBoundsException.class, () -> plist.applyDelta(oob));
		assertEquals(2, plist.size());
		assertSame(first, plist.get(0));
		assertSame(second, plist.get(1));
		assertEquals(11, first.getOnline());
		assertEquals(22, second.getOnline());

		// 同一条增量内operations先于changed应用，changed抛出时整个应用中止：tmp不提交回list
		//（列表不变），不存在"越界changed只跳过自己、operations仍生效"的部分应用。
		@SuppressWarnings("unchecked")
		var mixedChange = (List2Change<BLoad>)plist.createChange(null);
		mixedChange.getOperations().addAll(Zeze.Transaction.Collections.List2TestSupport.clearOperation());
		mixedChange.getChanged().put(new BeanChange(0, null), new OutInt(99));
		var mixed = Map2TestSupport.encode(mixedChange);
		assertThrows(IndexOutOfBoundsException.class, () -> plist.applyDelta(mixed));
		assertEquals(2, plist.size());
		assertSame(first, plist.get(0));
		assertSame(second, plist.get(1));
		assertEquals(11, first.getOnline());
		assertEquals(22, second.getOnline());
	}

	@Test
	public void testMapChangedKeyMissingThrows() {
		var pmap = new PMap2<>(Long.class, BLoad.class);

		// 正常收集侧 Map2Change 只保留最终 map 中仍为同一 Bean 的 key，
		// 回放时若原位编辑的目标键缺失，应拒绝应用。
		var missChange = Map2TestSupport.wireChange(pmap);
		missChange.getChangedWithKey().put(12345L, new BeanChange(0, null));
		var missing = Map2TestSupport.encode(missChange);
		assertThrows(IllegalStateException.class, () -> pmap.applyDelta(missing));
		assertEquals(0, pmap.size());
	}
}

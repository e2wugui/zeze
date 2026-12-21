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
public class TestPList2FollowerApplyOutOfBounds {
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

		// 正常encode侧List2Change.encode只保留最终列表中存在的bean并按最终列表计算index，
		// follower侧越界只可能来自先行分歧（日志丢失/重复/交错应用）：直接get抛
		// IndexOutOfBoundsException，由驱动方裁决（raft路径Rocks.followerApply统一catch
		// +fatalKill；History回放路径批中断）。抛出时list未提交，容器保持原状。
		@SuppressWarnings("unchecked")
		var oobLog = (List2Change<BLoad>)plist.createChange(null);
		oobLog.getChanged().put(new BeanChange(0, null), new OutInt(plist.size())); // ==size，越上界
		var oob = Map2TestSupport.encode(oobLog);
		assertThrows(IndexOutOfBoundsException.class, () -> plist.applyDelta(oob));
		assertEquals(2, plist.size());
		assertSame(first, plist.get(0));
		assertSame(second, plist.get(1));
		assertEquals(11, first.getOnline());
		assertEquals(22, second.getOnline());

		// 同一条日志内operations先于changed应用，changed抛出时整个应用中止：tmp不提交回list
		//（列表不变），不存在"越界changed只跳过自己、operations仍生效"的部分应用。
		@SuppressWarnings("unchecked")
		var mixedLog = (List2Change<BLoad>)plist.createChange(null);
		mixedLog.getOperations().addAll(Zeze.Transaction.Collections.List2TestSupport.clearOperation());
		mixedLog.getChanged().put(new BeanChange(0, null), new OutInt(99));
		var mixed = Map2TestSupport.encode(mixedLog);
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
		// follower侧取不到key只可能来自先行分歧：拒绝应用。
		// （replaced正常安装路径需要map-capable bean，由TestMap2FollowerApplyMapKey等覆盖。）
		var missLog = Map2TestSupport.wireLog(pmap);
		missLog.getChangedWithKey().put(12345L, new BeanChange(0, null));
		var missing = Map2TestSupport.encode(missLog);
		assertThrows(IllegalStateException.class, () -> pmap.applyDelta(missing));
		assertEquals(0, pmap.size());
	}
}

package Zeze.Transaction;

import Zeze.Transaction.Collections.PMap2;
import demo.Game.BItem;

/** 仅在 JMH 中复用自建的映射和元素，避免把创建对象的成本计入挂接基准。 */
public final class MapRootFixture {
	private final PMap2<Long, BItem> map = new PMap2<>(Long.class, BItem.class);
	private final Bean[] nodes;
	private final Record.RootInfo root = new Record.RootInfo(null, new TableKey(1, 1L));

	public MapRootFixture(int size) {
		// resetRootInfo 只清理单个节点，预先保存每个 BItem 的动态字段及其默认值。
		nodes = new Bean[1 + 3 * size];
		nodes[0] = map;
		int next = 1;
		for (int i = 0; i < size; i++) {
			var item = new BItem();
			map.put((long)i, item);
			nodes[next++] = item;
			nodes[next++] = item.getExtra();
			nodes[next++] = item.getExtra().getBean();
		}
	}

	public PMap2<Long, BItem> reattach() {
		for (var node : nodes)
			node.resetRootInfo();
		map.initRootInfo(root, null);
		return map;
	}
}

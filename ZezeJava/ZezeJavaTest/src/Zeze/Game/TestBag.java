package Zeze.Game;

import Zeze.Builtin.Game.Bag.BBagKey;
import Zeze.Transaction.Procedure;
import demo.App;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@SuppressWarnings("DataFlowIssue")
public class TestBag {
	public static final int ADD_NUM = 100;          // add item num
	public static final int ADD_PILE_NUM = 10;      // 添加的格子数量
	public static final int MIN_ITEM_ID = 100;      // item编号起始值
	public static final int MAX_GRID_CAPACITY = 99; // 每个格子堆叠上限
	public static final int SECOND_REMOVE_NUM = 10; // 第二次删除的item数量 应小于ADD_NUM/2
	public static final int MAX_BAG_CAPACITY = 100; // 背包容量
	public static final long ROLE_ID = 1;           // BBagKey(roleId, bagName) 分区键

	private @Nullable IntUnaryOperator previousPileMax;

	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.startInstance();
		previousPileMax = App.getInstance().BagModule.funcItemPileMax;
		App.getInstance().BagModule.funcItemPileMax = itemId -> MAX_GRID_CAPACITY;
	}

	@AfterEach
	public final void testCleanup() {
		try {
			clearBag();
		} finally {
			App.getInstance().BagModule.funcItemPileMax = previousPileMax;
		}
	}

	private static void clearBag() {
		Assertions.assertEquals(Procedure.Success, demo.App.getInstance().Zeze.newProcedure(TestBag::preRemove, "BagPreRemove").call());
	}

	@Test
	public void splitStacksMoveRemoveAndRefillEmptySlots() {
		clearBag();
		addStacks();
		splitEvenly();
		removeItems();
		refillEmptySlots();
	}

	private static void addStacks() {
		var ret = demo.App.getInstance().Zeze.newProcedure(() -> {
			var bag = App.getInstance().BagModule.open(ROLE_ID, "test1");
			bag.setCapacity(MAX_BAG_CAPACITY);
			for (int i = MIN_ITEM_ID; i < MIN_ITEM_ID + ADD_PILE_NUM; i++) {
				// bag.GetItemPileMax() TODO阶段，默认99
				// 占用两个格子，第1个99个，第二个1个
				var code = bag.add(i, ADD_NUM);
				Assertions.assertEquals(0, code);
			}
			// 总共占用20个格子
			Assertions.assertEquals(ADD_PILE_NUM * 2, bag.getBean().getItems().size());
			return Procedure.Success;
		}, "test1_Add").call();
		Assertions.assertEquals(Procedure.Success, ret);
	}

	private static void splitEvenly() {
		var ret = demo.App.getInstance().Zeze.newProcedure(() -> {
			var bag = demo.App.getInstance().BagModule.open(ROLE_ID, "test1");
			Assertions.assertEquals(ADD_PILE_NUM * 2, bag.getBean().getItems().size());
			int moveNum = MAX_GRID_CAPACITY - (ADD_NUM / 2);
			for (int i = 0; i < ADD_PILE_NUM * 2; i += 2) {
				int code = bag.move(i, i + 1, moveNum);
				Assertions.assertEquals(0, code);
				Assertions.assertEquals(ADD_NUM / 2, bag.getBean().getItems().get(i).getNumber());
				Assertions.assertEquals(ADD_NUM / 2, bag.getBean().getItems().get(i + 1).getNumber());
			}
			return Procedure.Success;
		}, "test2_Move").call();
		Assertions.assertEquals(Procedure.Success, ret);
	}

	private static void removeItems() {
		var ret = demo.App.getInstance().Zeze.newProcedure(() -> {
			var bag = demo.App.getInstance().BagModule.open(ROLE_ID, "test1");
			Assertions.assertEquals(ADD_PILE_NUM * 2, bag.getBean().getItems().size());
			for (int i = MIN_ITEM_ID; i < MIN_ITEM_ID + ADD_PILE_NUM; i++) {
				var code = bag.remove(i, ADD_NUM / 2);
				Assertions.assertTrue(code);
			}
			Assertions.assertEquals(ADD_PILE_NUM, bag.getBean().getItems().size());
			for (int i = MIN_ITEM_ID; i < MIN_ITEM_ID + ADD_PILE_NUM; i++) {
				var code = bag.remove(i, SECOND_REMOVE_NUM);
				Assertions.assertTrue(code);
			}
			for (int i = 1; i < ADD_PILE_NUM * 2; i += 2) {
				Assertions.assertEquals(ADD_NUM / 2 - SECOND_REMOVE_NUM, bag.getBean().getItems().get(i).getNumber());
			}
			return Procedure.Success;
		}, "test3_Remove").call();
		Assertions.assertEquals(Procedure.Success, ret);
	}

	private static void refillEmptySlots() {
		var ret = demo.App.getInstance().Zeze.newProcedure(() -> {
			var bag = demo.App.getInstance().BagModule.open(ROLE_ID, "test1");
			Assertions.assertEquals(ADD_PILE_NUM, bag.getBean().getItems().size());
			// 移动物品到空格子
			int moveNum = (ADD_NUM / 2 - SECOND_REMOVE_NUM) / 2;
			for (int i = 1; i < ADD_PILE_NUM * 2; i += 2) {
				var code = bag.move(i, i - 1, moveNum);
				Assertions.assertEquals(0, code);
				Assertions.assertEquals(moveNum, bag.getBean().getItems().get(i - 1).getNumber());
				Assertions.assertEquals(ADD_NUM / 2 - SECOND_REMOVE_NUM - moveNum, bag.getBean().getItems().get(i).getNumber());
			}
			Assertions.assertEquals(ADD_PILE_NUM * 2, bag.getBean().getItems().size());
			return Procedure.Success;
		}, "test4_Move").call();
		Assertions.assertEquals(Procedure.Success, ret);
	}

	private static long preRemove() {
		var table = App.getInstance().BagModule.getTable();
		table.remove(new BBagKey(ROLE_ID, "test1"));
		return Procedure.Success;
	}
}

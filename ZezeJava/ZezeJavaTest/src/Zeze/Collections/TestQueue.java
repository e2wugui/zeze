package Zeze.Collections;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.atomic.AtomicInteger;
import Zeze.BMyBean;
import Zeze.Transaction.Procedure;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class TestQueue {
	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	@Test
	public void addWalksAndPopsInInsertionOrder() throws Exception {
		checkQueue("addOrder", false);
	}

	@Test
	public void pushWalksAndPopsNewestFirst() throws Exception {
		checkQueue("pushOrder", true);
	}

	private static void checkQueue(String name, boolean push) throws Exception {
		var app = requireNonNull(demo.App.getInstance().Zeze);
		var queue = app.getQueueModule().open(name, BMyBean.class);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			queue.clear();
			Assertions.assertTrue(queue.isEmpty());
			for (int i = 0; i < 10; i++) {
				var bean = new BMyBean();
				bean.setI(i);
				if (push)
					queue.push(bean);
				else
					queue.add(bean);
			}
			Assertions.assertEquals(10, queue.size());
			Assertions.assertEquals(push ? 9 : 0, requireNonNull(queue.peek()).getI());
			return Procedure.Success;
		}, name + ".insert").call());

		var count = new AtomicInteger();
		queue.walk((key, value) -> {
			int index = count.getAndIncrement();
			Assertions.assertTrue(index < 10);
			Assertions.assertEquals(push ? 9 - index : index, value.getI());
			return true;
		});
		Assertions.assertEquals(10, count.get());

		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals(10, queue.size());
			for (int i = 0; i < 10; i++)
				Assertions.assertEquals(push ? 9 - i : i, requireNonNull(queue.pop()).getI());
			Assertions.assertEquals(0, queue.size());
			Assertions.assertTrue(queue.isEmpty());
			return Procedure.Success;
		}, name + ".pop").call());
	}

	@Test
	public final void test7_QueueDrainThenPushAdd() {
		// FND10 coll-01回归：排空（poll清空最后节点）→push→add曾产生零链接尾节点——add的值
		// 从head不可达（数据丢失）且count虚高。修复后poll排空同步清尾键，衔接后数据全可达。
		// 先完全排空再做绝对断言，对历史残留数据免疫。
		var ret = requireNonNull(demo.App.getInstance().Zeze).newProcedure(() -> {
			var queue = requireNonNull(demo.App.getInstance().Zeze).getQueueModule().open("test7", BMyBean.class);
			for (int round = 0; round < 3; round++) { // 多轮覆盖"再排空再灌"的循环路径
				while (queue.poll() != null) {
					// 完全排空
				}
				var stackBean = new BMyBean();
				stackBean.setI(100);
				queue.push(stackBean);
				var queueBean = new BMyBean();
				queueBean.setI(200);
				queue.add(queueBean);
				Assertions.assertEquals(2, queue.size());
				// push的值在头；add的值必须可达（修复前第二个poll返回null且size虚高2不归零）
				Assertions.assertEquals(100, requireNonNull(queue.poll()).getI());
				Assertions.assertEquals(200, requireNonNull(queue.poll()).getI());
				Assertions.assertNull(queue.poll());
				Assertions.assertEquals(0, queue.size());
			}
			return Procedure.Success;
		}, "test7_QueueDrainThenPushAdd").call();
		Assertions.assertEquals(Procedure.Success, ret);
	}
}

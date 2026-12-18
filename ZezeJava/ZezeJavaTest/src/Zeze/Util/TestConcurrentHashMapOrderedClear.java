package Zeze.Util;

import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Util.ConcurrentHashMapOrdered;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND4-14：clear() 三步（queue.clear/map.clear/size.set(0)）非原子，与并发 put 交错时
 * increment 被 set(0) 覆盖——map 有条目而 size==0/isEmpty，后续 remove 再减成负数，
 * 永久错乱。修复：clear 整体替换 state（queue/map/size 三组件单一引用），旧 state 上
 * 迟到增量落在废弃对象上；静止后 size() 与可见条目数必须一致。
 * 竞态窗口窄（两条指令），红为压测概率形态：8线程put持续满载×500ms×clear满频。
 */
@Fast
public class TestConcurrentHashMapOrderedClear {

	@Test
	public void testClearPutRaceSizeConsistency() throws Exception {
		var m = new ConcurrentHashMapOrdered<Integer, Integer>();
		var keyGen = new AtomicInteger();
		var running = new AtomicBoolean(true);
		var start = new CyclicBarrier(10);
		var workers = new ArrayList<FutureTask<Integer>>();
		try {
			for (int i = 0; i < 9; i++) {
				boolean clear = i == 8;
				var worker = new FutureTask<Integer>(() -> {
					start.await(5, TimeUnit.SECONDS);
					int operations = 0;
					while (running.get()) {
						if (clear)
							m.clear();
						else
							m.put(keyGen.incrementAndGet(), 1);
						operations++;
					}
					return operations;
				});
				workers.add(worker);
				Thread.ofPlatform().daemon().start(worker);
			}
			start.await(5, TimeUnit.SECONDS);
			Thread.sleep(500); // 保持原始满载窗口
		} finally {
			running.set(false);
		}
		for (var worker : workers)
			Assertions.assertTrue(worker.get(5, TimeUnit.SECONDS) > 0, "worker did not participate");

		// 静止后不变量：size() == 可见条目数，且非负
		var visible = new AtomicInteger();
		m.foreach((k, v) -> visible.incrementAndGet());
		Assertions.assertTrue(m.size() >= 0, "size不得为负: " + m.size());
		Assertions.assertEquals(visible.get(), m.size(),
				"静止后 size 必须等于可见条目数（clear与put竞态不得留下永久错乱）");
	}
}

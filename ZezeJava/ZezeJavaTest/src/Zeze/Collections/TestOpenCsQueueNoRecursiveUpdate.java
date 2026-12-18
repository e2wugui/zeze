package Zeze.Collections;

import Zeze.Application;
import Zeze.Config;
import harness.FastServerIds;
import demo.Bean1;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND12 coll-01回归：Queue.Module.openCsQueue原在queues.computeIfAbsent的映射
 * 函数内经CsQueue构造函数对同一个map嵌套_open(name@serverId)，两键哈希到同一桶
 * 时JDK对ReservationNode抛IllegalStateException("Recursive update")，且同名重试
 * 确定性复现——特定队列名永久无法打开（同型缺陷判例：LinkedMap.openConcurrent，
 * 其注释记载了同一个坑）。当前实现使用两个缓存分别保存普通队列与 CsQueue。
 * 修复前大量开名必命中桶碰撞（JDK实测约6.5%名字，随表增长递减），修复后必须
 * 全部成功；8000个名字跨多个表扩容阶段，兼顾捕捉率与用例时长。
 */
public class TestOpenCsQueueNoRecursiveUpdate {
	@Test
	public void testOpenManyNamesNoRecursiveUpdate() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_OPEN_CS_QUEUE_NO_RECURSIVE_UPDATE);
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl(FastServerIds.URL_TEST_OPEN_CS_QUEUE_NO_RECURSIVE_UPDATE);
		conf.getDatabaseConfMap().put("", db);
		var app = new Application("TestOpenCsQueueNoRecursiveUpdate", conf);
		try {
			app.start();
			var qm = app.getQueueModule();
			for (int i = 0; i < 8000; i++) {
				var name = "OpenCsQueue#" + i;
				var queue = qm.openCsQueue(name, Bean1.class);
				Assertions.assertEquals(name, queue.getName());
				if ((i & (i + 1)) == 0)
					Assertions.assertSame(queue, qm.openCsQueue(name, Bean1.class));
			}
		} finally {
			app.stop();
		}
	}
}

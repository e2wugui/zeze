package Temp;

import java.util.Objects;
import java.lang.ref.SoftReference;
import java.util.ArrayList;
import Zeze.Transaction.TableX;
import Zeze.Util.OutInt;
import Zeze.Util.TaskSpec;
import Zeze.Application;
import Zeze.Config;
import demo.Module1.tMemorySize;
import harness.ForkedJvm;
import demo.Bean1;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@ForkedJvm(maxHeapMb = 256)
public class TestMemoryTable {
	@Test
	public void test() throws Exception {
		Zeze.Metadata.Schema.builder().build();
		var config = new Config();
		config.setServiceManager("disable");
		config.setTakeoverMode("off");
		config.setServerId(1); // 子 JVM 使用单独工作目录
		var conf = new Config.TableConf();
		conf.setCacheCapacity(1);
		conf.setCacheFactor(1);
		config.setDefaultTableConf(conf);
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl("memory_table_pressure");
		config.getDatabaseConfMap().put("", db);
		var app = new Application("MemoryTable", config);
		try {
			var table = new tMemorySize();
			app.addTable("", table);
			app.start();
			for (boolean before : new boolean[]{false, true})
				for (boolean after : new boolean[]{false, true})
					checkTable(app, table, before, after);
		} finally {
			app.stop();
		}
	}

	private static void callNewLruHot(TableX<?, ?> table) throws ReflectiveOperationException {
		var tableCache = table.getCache();
		var method = Objects.requireNonNull(tableCache).getClass().getDeclaredMethod("newLruHot");
		method.setAccessible(true);
		method.invoke(tableCache);
	}

	private static void checkTable(Application app, tMemorySize table, boolean checkpoint1, boolean checkpoint2) throws Exception {
		var ref = new SoftReference<>(new OutInt(1234));

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertNull(table.get(123L));
			Assertions.assertNull(table.get(456L));
			return 0L;
		}, "get0")).call());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			table.put(123L, new Bean1(1));
			table.put(456L, new Bean1(2));
			return 0L;
		}, "put")).call());

		Assertions.assertEquals(2, table.getCacheSize());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertEquals(1, Objects.requireNonNull(table.get(123L)).getV1());
			Assertions.assertEquals(2, Objects.requireNonNull(table.get(456L)).getV1());
			return 0L;
		}, "get1")).call());

		if (checkpoint1)
			app.checkpointRun();

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertEquals(1, Objects.requireNonNull(table.get(123L)).getV1());
			Assertions.assertEquals(2, Objects.requireNonNull(table.get(456L)).getV1());
			return 0L;
		}, "get2")).call());

		callNewLruHot(table);
		Objects.requireNonNull(table.getCache()).cleanNow();

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertEquals(1, Objects.requireNonNull(table.get(123L)).getV1());
			Assertions.assertEquals(2, Objects.requireNonNull(table.get(456L)).getV1());
			return 0L;
		}, "get3")).call());

		// 在限堆子进程内逐步施压，软引用清空即停止，不以抛出 OOM 为成功条件。
		var pressure = new ArrayList<byte[]>();
		try {
			while (!ref.refersTo(null))
				pressure.add(new byte[256 * 1024]);
		} catch (OutOfMemoryError exhausted) {
			if (!ref.refersTo(null))
				throw exhausted;
		} finally {
			pressure.clear();
		}
		Assertions.assertNull(ref.get());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertEquals(1, Objects.requireNonNull(table.get(123L)).getV1());
			Assertions.assertEquals(2, Objects.requireNonNull(table.get(456L)).getV1());
			return 0L;
		}, "get4")).call());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			table.remove(123L);
			table.remove(456L);
			return 0L;
		}, "remove")).call());

		Assertions.assertEquals(0, table.getCacheSize());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertNull(table.get(123L));
			Assertions.assertNull(table.get(456L));
			return 0L;
		}, "get5")).call());

		if (checkpoint2)
			app.checkpointRun();

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertNull(table.get(123L));
			Assertions.assertNull(table.get(456L));
			return 0L;
		}, "get6")).call());

		callNewLruHot(table);
		Objects.requireNonNull(table.getCache()).cleanNow();

		Assertions.assertEquals(0, table.getCacheSize());

		Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
			Assertions.assertNull(table.get(123L));
			Assertions.assertNull(table.get(456L));
			return 0L;
		}, "get7")).call());
	}
}

package Zeze.Dbh2.Master;

import harness.Extra;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import java.util.concurrent.TimeUnit;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.GetBuckets;
import Zeze.Config;
import Zeze.Net.Binary;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Master 读路径与分桶写入（endSplit/endMove 持table.lock改buckets）的并发安全：
 * ProcessGetBucketsRequest 返回的必须是快照——bug时直接返回表引用，
 * rpc序列化遍历TreeMap与写并发会CME/脏结构（分桶完成瞬间客户端reload是常态）。
 */
@Fast
@Extra
public class TestMasterGetBucketsSnapshot {

	private static BBucketMeta.Data newBucket(Binary keyFirst, Binary keyLast) {
		var bucket = new BBucketMeta.Data();
		bucket.setDatabaseName("db1");
		bucket.setTableName("t1");
		bucket.setRaftConfig("");
		bucket.setKeyFirst(keyFirst);
	 bucket.setKeyLast(keyLast);
		return bucket;
	}

	// Master构造时扫描home目录自动注册db1（预建目录），这里反射取回实例用于播种数据。
	@SuppressWarnings("unchecked")
	private static MasterDatabase getDatabase(Master master, String name) throws Exception {
		Field field = Master.class.getDeclaredField("databases");
		field.setAccessible(true);
		return ((ConcurrentHashMap<String, MasterDatabase>)field.get(master)).get(name);
	}

	@Test
	public void testSnapshotIsolation(@TempDir Path home) throws Exception {
		Files.createDirectory(home.resolve("db1"));
		var master = new Master(home.toString(), new Config());
		try {
			var db = getDatabase(master, "db1");
			var table = new MasterTable.Data();
			table.buckets.put(Binary.Empty, newBucket(Binary.Empty, new Binary(new byte[]{5})));
			db.getTables().put("t1", table);

			var r = new GetBuckets();
			r.Argument.setDatabase("db1");
			r.Argument.setTable("t1");
			Assertions.assertEquals(0, master.ProcessGetBucketsRequest(r));
			// 返回的必须是快照，不能共享底层可变结构（bug时Result就是table本身）。
			Assertions.assertNotSame(table, r.Result);
			Assertions.assertEquals(1, r.Result.getBuckets().size());

			// 修改原表不影响已取到的快照。
			table.buckets.put(new Binary(new byte[]{5}), newBucket(new Binary(new byte[]{5}), Binary.Empty));
			Assertions.assertEquals(1, r.Result.getBuckets().size());
		} finally {
			master.close();
		}
	}

	@Test
	public void testConcurrentReadVsWrite(@TempDir Path home) throws Exception {
		Files.createDirectory(home.resolve("db1"));
		var master = new Master(home.toString(), new Config());
		var key2 = new Binary(new byte[]{5});
		try {
			var db = getDatabase(master, "db1");
			var table = new MasterTable.Data();
			table.buckets.put(Binary.Empty, newBucket(Binary.Empty, Binary.Empty));
			db.getTables().put("t1", table);

			// 写线程模拟endSplit/endMove：持table.lock增删桶。
			var stop = new AtomicBoolean(false);
			var firstWrite = new java.util.concurrent.CountDownLatch(1);
			var writer = new java.util.concurrent.FutureTask<Void>(() -> {
				int i = 0;
				while (!stop.get()) {
					table.lock();
					try {
						if ((i++ & 1) == 0) {
							table.buckets.put(Binary.Empty, newBucket(Binary.Empty, key2));
							table.buckets.put(key2, newBucket(key2, Binary.Empty));
						} else {
							table.buckets.put(Binary.Empty, newBucket(Binary.Empty, Binary.Empty));
							table.buckets.remove(key2);
						}
						firstWrite.countDown();
					} finally {
						table.unlock();
					}
				}
				return null;
			});
			Thread.ofPlatform().start(writer);
			try {
				Assertions.assertTrue(firstWrite.await(5, TimeUnit.SECONDS));
				// 读线程走真实读路径：GetBuckets + 序列化。
				for (int i = 0; i < 20_000; ++i) {
					var r = new GetBuckets();
					r.Argument.setDatabase("db1");
					r.Argument.setTable("t1");
					Assertions.assertEquals(0, master.ProcessGetBucketsRequest(r));
					var wire = r.Result.encode();
					var snapshot = new MasterTable.Data();
					snapshot.decode(wire);
					Assertions.assertTrue(wire.isEmpty());
					var buckets = snapshot.getBuckets();
					var first = buckets.get(Binary.Empty);
					Assertions.assertEquals(Binary.Empty, first.getKeyFirst());
					if (buckets.size() == 1)
						Assertions.assertEquals(Binary.Empty, first.getKeyLast());
					else {
						Assertions.assertEquals(2, buckets.size());
						Assertions.assertEquals(key2, first.getKeyLast());
						Assertions.assertEquals(key2, buckets.get(key2).getKeyFirst());
						Assertions.assertEquals(Binary.Empty, buckets.get(key2).getKeyLast());
					}
				}
			} finally {
				stop.set(true);
				writer.get(10, TimeUnit.SECONDS);
			}
		} finally {
			master.close();
		}
	}
}

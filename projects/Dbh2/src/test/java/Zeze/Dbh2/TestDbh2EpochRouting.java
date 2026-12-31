package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 统一 (bucketId, epoch) 校验与客户端自动路由刷新测试：
 * 1) Get / Walk / WalkKey / PrepareBatch 对错误的 bucketId 或 epoch 统一返回 eEpochMismatch；
 * 2) Dbh2AgentManager.commit() 收到 EpochMismatchException / BucketMigratingException 自动刷新表路由缓存。
 */
@Fast
@Timeout(60)
public class TestDbh2EpochRouting {

	private static int[] allocatePorts(int count) throws Exception {
		var sockets = new ArrayList<ServerSocket>(count);
		try {
			var ports = new int[count];
			for (int i = 0; i < count; ++i) {
				var ss = new ServerSocket(0);
				sockets.add(ss);
				ports[i] = ss.getLocalPort();
			}
			return ports;
		} finally {
			for (var ss : sockets)
				ss.close();
		}
	}

	private static String buildRaftConfig(int[] ports) {
		return """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
				</raft>
				""".formatted(ports[0], ports[1], ports[2]);
	}

	@Test
	void testUnifiedBucketIdAndEpochEnforcementAcrossAllOperations(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var db = new RocksDatabase(tempDir.resolve("epoch_enforce").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = RaftBucketTopologySupport.startBucket(db, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			RaftBucketTopologySupport.initServingBucket(agent, "db", "t1", 7L, 3L);

			var k = new Binary(new byte[]{1});
			var v = new Binary(new byte[]{42});

			// 正常 (bucketId=7, epoch=3) 读写成功
			var goodBatch = new BPrepareBatch.Data("", "db", "t1", 7L, 3L, null);
			goodBatch.getBatch().setTid(1L);
			goodBatch.getBatch().getPuts().put(k, v);
			assertEquals(0L, agent.prepareBatch(goodBatch).await().get().getResultCode());
			assertEquals(0L, agent.commitBatch(1L).await().get().getResultCode());
			assertEquals(Dbh2Agent.GetStatus.OK, agent.get("db", "t1", k, 7L, 3L).status());
			assertEquals(0L, agent.walk(Binary.Empty, 10, false, null, 7L, 3L).getResultCode());
			assertEquals(0L, agent.walkKey(Binary.Empty, 10, false, null, 7L, 3L).getResultCode());

			// 显式空键为降序起点（hasExclusiveStartKey=true, desc=true）必须返回空结果且 bucketEnd=true（绝不误扫整桶）
			var descEmptyWalk = agent.walk(Binary.Empty, true, 10, true, null, 7L, 3L);
			assertEquals(0L, descEmptyWalk.getResultCode());
			assertTrue(descEmptyWalk.Result.getKeyValues().isEmpty());
			assertTrue(descEmptyWalk.Result.isBucketEnd());
			var descEmptyWalkKey = agent.walkKey(Binary.Empty, true, 10, true, null, 7L, 3L);
			assertEquals(0L, descEmptyWalkKey.getResultCode());
			assertTrue(descEmptyWalkKey.Result.getKeys().isEmpty());
			assertTrue(descEmptyWalkKey.Result.isBucketEnd());

			// 服务端 proposeLimit <= 0 必须直接返回 (empty, bucketEnd=true)，杜绝矛盾的 bucketEnd=false 死循环
			var zeroLimitWalk = agent.walk(Binary.Empty, false, 0, false, null, 7L, 3L);
			assertEquals(0L, zeroLimitWalk.getResultCode());
			assertTrue(zeroLimitWalk.Result.getKeyValues().isEmpty());
			assertTrue(zeroLimitWalk.Result.isBucketEnd());
			var negLimitWalkKey = agent.walkKey(Binary.Empty, false, -3, true, null, 7L, 3L);
			assertEquals(0L, negLimitWalkKey.getResultCode());
			assertTrue(negLimitWalkKey.Result.getKeys().isEmpty());
			assertTrue(negLimitWalkKey.Result.isBucketEnd());

			// 单页响应字节预算：写入 3 条 1KB 记录并设预算 1500B，即使 proposeLimit=5000 也必须按字节预算分段返回 bucketEnd=false 并可无漏翻页
			var bigBytes = new byte[1024];
			java.util.Arrays.fill(bigBytes, (byte)7);
			var bigVal = new Binary(bigBytes);
			var bigBatch = new BPrepareBatch.Data("", "db", "t1", 7L, 3L, null);
			bigBatch.getBatch().setTid(10L);
			bigBatch.getBatch().getPuts().put(new Binary(new byte[]{10}), bigVal);
			bigBatch.getBatch().getPuts().put(new Binary(new byte[]{20}), bigVal);
			bigBatch.getBatch().getPuts().put(new Binary(new byte[]{30}), bigVal);
			assertEquals(0L, agent.prepareBatch(bigBatch).await().get().getResultCode());
			assertEquals(0L, agent.commitBatch(10L).await().get().getResultCode());
			for (var node : nodes)
				node.setMaxWalkResponseBytesForTest(1500L);
			var seenAsc = new java.util.ArrayList<Binary>();
			Binary cursor = Binary.Empty;
			boolean hasCursor = false;
			int pages = 0;
			while (true) {
				var page = agent.walk(cursor, hasCursor, 5000, false, null, 7L, 3L);
				assertEquals(0L, page.getResultCode());
				pages++;
				for (var kv : page.Result.getKeyValues()) {
					seenAsc.add(kv.getKey());
					cursor = kv.getKey();
					hasCursor = true;
				}
				if (page.Result.isBucketEnd())
					break;
				assertTrue(pages <= 10, "单页字节预算分页必须严格向前推进不死循环");
			}
			assertEquals(4, seenAsc.size(), "按字节预算自动分页必须无漏无重扫完桶内全部 4 条记录");
			assertTrue(pages >= 3, "受 1500B 字节预算约束应至少拆分为 3 页，而非单页 5000 条一次塞爆");

			// 错误 epoch=2 -> 全部返回 EPOCH_MISMATCH
			assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH, agent.get("db", "t1", k, 7L, 2L).status());
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walk(Binary.Empty, 10, false, null, 7L, 2L).getResultCode()));
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walkKey(Binary.Empty, 10, false, null, 7L, 2L).getResultCode()));
			var wrongEpoch = new BPrepareBatch.Data("", "db", "t1", 7L, 2L, null);
			wrongEpoch.getBatch().setTid(2L);
			wrongEpoch.getBatch().getPuts().put(k, v);
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.prepareBatch(wrongEpoch).await().get().getResultCode()));

			// 错误 bucketId=8 -> 全部返回 EPOCH_MISMATCH
			assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH, agent.get("db", "t1", k, 8L, 3L).status());
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walk(Binary.Empty, 10, false, null, 8L, 3L).getResultCode()));
			var wrongBucket = new BPrepareBatch.Data("", "db", "t1", 8L, 3L, null);
			wrongBucket.getBatch().setTid(3L);
			wrongBucket.getBatch().getPuts().put(k, v);
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.prepareBatch(wrongBucket).await().get().getResultCode()));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, db);
		}
	}

	@Test
	void testClientCommitReloadsTableRouteOnEpochMismatchAndMigrating(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var getBucketsCalls = new AtomicInteger();
		var updatedMeta = new BBucketMeta.Data();
		updatedMeta.setBucketId(1L);
		updatedMeta.setEpoch(2L);
		updatedMeta.setDatabaseName("db");
		updatedMeta.setTableName("t1");
		updatedMeta.setRaftConfig("new-raft");
		updatedMeta.setKeyFirst(Binary.Empty);
		updatedMeta.setKeyLast(Binary.Empty);
		var updatedTable = new MasterTable.Data();
		updatedTable.getBuckets().put(Binary.Empty, updatedMeta);

		var stubMaster = new MasterAgent(new Config()) {
			@Override
			public MasterTable.Data getBuckets(String databaseName, String tableName) {
				getBucketsCalls.incrementAndGet();
				return updatedTable;
			}
		};

		var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir);
		var manager = new Dbh2AgentManager(Config.load(cfgXml.toString())) {
			@Override
			public MasterAgent openMasterAgent(String masterName) {
				return stubMaster;
			}
		};
		try {
			// 注入已绑定 master 连接，确保 reloadTablesForBatches 同步执行 reload
			var masterConnClass = Class.forName("Zeze.Dbh2.Dbh2AgentManager$MasterConnection");
			var ctor = masterConnClass.getDeclaredConstructor(String.class, MasterAgent.class);
			ctor.setAccessible(true);
			var masterField = Dbh2AgentManager.class.getDeclaredField("master");
			masterField.setAccessible(true);
			masterField.set(manager, ctor.newInstance("127.0.0.1_11000", stubMaster));

			var mode = new AtomicInteger(0);
			var caField = Dbh2AgentManager.class.getDeclaredField("commitAgent");
			caField.setAccessible(true);
			var oldCa = (CommitAgent)caField.get(manager);
			oldCa.stop();
			caField.set(manager, new CommitAgent(true) {
				@Override
				public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
					if (mode.get() == 0)
						throw new CommitRocks.EpochMismatchException(new RuntimeException("epoch mismatch"));
					throw new CommitRocks.BucketMigratingException(new RuntimeException("bucket migrating"));
				}
			});

			var batches = new BPrepareBatches.Data();
			var pb = new BPrepareBatch.Data("127.0.0.1_11000", "db", "t1", 1L, 1L, null);
			pb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			batches.getDatas().put("old-raft", pb);

			assertThrows(CommitRocks.EpochMismatchException.class, () -> manager.commit(batches));
			assertEquals(1, getBucketsCalls.get());
			assertEquals(2L, manager.locateBucketMeta(stubMaster, "127.0.0.1_11000", "db", "t1", Binary.Empty).getEpoch());

			mode.set(1);
			assertThrows(CommitRocks.BucketMigratingException.class, () -> manager.commit(batches));
			assertEquals(2, getBucketsCalls.get());
		} finally {
			manager.stop();
		}
	}

	@Test
	void testFindSurvivesSustainedFrozenBackoffAndWalkZeroLimitNoRpc(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raft = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19610"/>
					<node Host="127.0.0.1" Port="19611"/>
					<node Host="127.0.0.1" Port="19612"/>
				</raft>
				""";
		var meta = new BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setDatabaseName("db");
		meta.setTableName("t1");
		meta.setRaftConfig(raft);
		meta.setKeyFirst(Binary.Empty);
		meta.setKeyLast(Binary.Empty);
		var tableData = new MasterTable.Data();
		tableData.getBuckets().put(Binary.Empty, meta);

		var getCalls = new AtomicInteger();
		var walkCalls = new AtomicInteger();
		var reloadCalls = new AtomicInteger();
		var stubMaster = new MasterAgent(new Config()) {
			@Override
			public void createTableAsync(String database, String tableName,
										 Zeze.Util.Action3<Integer, Boolean, MasterTable.@org.jspecify.annotations.Nullable Data> callback) {
				try {
					callback.run(0, true, tableData);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}

			@Override
			public MasterTable.Data getBuckets(String databaseName, String tableName) {
				reloadCalls.incrementAndGet();
				return tableData;
			}
		};
		var stubAgent = new Dbh2Agent(raft) {
			@Override
			public GetResult get(String databaseName, String tableName, Binary key,
								 long expectedBucketId, long expectedEpoch) {
				// 连续返回 8 次 MIGRATING（含指数退避 >1s，超过旧版 775ms 空转窗口），第 9 次恢复 OK
				if (getCalls.incrementAndGet() <= 8)
					return new GetResult(GetStatus.MIGRATING, null);
				return new GetResult(GetStatus.OK, Zeze.Serialize.ByteBuffer.Wrap(new byte[]{77}));
			}

			@Override
			public Zeze.Builtin.Dbh2.Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc,
											   byte @org.jspecify.annotations.Nullable [] prefix,
											   long expectedBucketId, long expectedEpoch) {
				walkCalls.incrementAndGet();
				return new Zeze.Builtin.Dbh2.Walk();
			}
		};

		var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir);
		var manager = new Dbh2AgentManager(Config.load(cfgXml.toString())) {
			@Override
			public MasterAgent openDatabase(String masterName, String databaseName) {
				return stubMaster;
			}

			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return stubAgent;
			}
		};
		try {
			manager.putBuckets(tableData, "127.0.0.1_11000", "db", "t1");
			var dbConf = new Config.DatabaseConf();
			dbConf.setDatabaseType(Config.DbType.Dbh2);
			dbConf.setDatabaseUrl("dbh2://127.0.0.1:11000/db");
			dbConf.setName("dbh2");
			var database = new Database(null, manager, dbConf);
			database.start();
			var table = (Database.Dbh2Table)database.openTable("t1", 1);
			table.waitReady();

			// 1. find() 按时间预算 + 指数退避渡过 >1s 的 FROZEN 冻结窗并成功返回
			var found = table.find(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{1}));
			assertNotNull(found);
			assertEquals(77, found.Bytes[found.ReadIndex]);
			assertEquals(9, getCalls.get());
			assertEquals(8, reloadCalls.get());

			// 2. proposeLimit <= 0 立即返回 null，不发任何桶 RPC
			assertNull(table.walk(null, 0, (k, v) -> true));
			assertNull(table.walkKey(null, -5, k -> true));
			assertEquals(0, walkCalls.get(), "proposeLimit<=0 不得发起任何桶 RPC");

			// 3. putBuckets 按拓扑 epochSum 单调不减合并，迟到的旧快照绝不覆盖已生效的高 epoch 拓扑
			var newerMeta = meta.copy();
			newerMeta.setEpoch(3L);
			var newerTable = new MasterTable.Data();
			newerTable.getBuckets().put(Binary.Empty, newerMeta);
			manager.putBuckets(newerTable, "127.0.0.1_11000", "db", "t1");
			assertEquals(3L, manager.locateBucketMeta(stubMaster, "127.0.0.1_11000", "db", "t1", Binary.Empty).getEpoch());

			var staleOldTable = new MasterTable.Data();
			var staleMeta = meta.copy();
			staleMeta.setEpoch(1L);
			staleOldTable.getBuckets().put(Binary.Empty, staleMeta);
			manager.putBuckets(staleOldTable, "127.0.0.1_11000", "db", "t1");
			assertEquals(3L, manager.locateBucketMeta(stubMaster, "127.0.0.1_11000", "db", "t1", Binary.Empty).getEpoch(),
					"迟到的低 epoch 快照不得回退覆盖已缓存的高 epoch 拓扑");
		} finally {
			manager.stop();
			stubAgent.close();
		}
	}

	@Test
	void testReclaimedColdBucketReloadsOnTimeoutAndOnMasterCommitServersResetsVersion(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var oldRaft = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19620"/>
					<node Host="127.0.0.1" Port="19621"/>
					<node Host="127.0.0.1" Port="19622"/>
				</raft>
				""";
		var newRaft = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19630"/>
					<node Host="127.0.0.1" Port="19631"/>
					<node Host="127.0.0.1" Port="19632"/>
				</raft>
				""";
		var oldMeta = new BBucketMeta.Data();
		oldMeta.setBucketId(1L);
		oldMeta.setEpoch(1L);
		oldMeta.setDatabaseName("db");
		oldMeta.setTableName("t1");
		oldMeta.setRaftConfig(oldRaft);
		oldMeta.setKeyFirst(Binary.Empty);
		oldMeta.setKeyLast(Binary.Empty);
		var oldTable = new MasterTable.Data();
		oldTable.getBuckets().put(Binary.Empty, oldMeta);

		var newMeta = oldMeta.copy();
		newMeta.setBucketId(2L);
		newMeta.setEpoch(1L);
		newMeta.setRaftConfig(newRaft);
		var newTable = new MasterTable.Data();
		newTable.getBuckets().put(Binary.Empty, newMeta);

		var migrated = new java.util.concurrent.atomic.AtomicBoolean(false);
		var oldGetCalls = new AtomicInteger();
		var newGetCalls = new AtomicInteger();
		var stubMaster = new MasterAgent(new Config()) {
			@Override
			public void createTableAsync(String database, String tableName,
										 Zeze.Util.Action3<Integer, Boolean, MasterTable.@org.jspecify.annotations.Nullable Data> callback) {
				try {
					callback.run(0, true, oldTable);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}

			@Override
			public MasterTable.Data getBuckets(String databaseName, String tableName) {
				return migrated.get() ? newTable : oldTable;
			}
		};
		var deadOldAgent = new Dbh2Agent(oldRaft) {
			@Override
			public GetResult get(String databaseName, String tableName, Binary key,
								 long expectedBucketId, long expectedEpoch) {
				oldGetCalls.incrementAndGet();
				throw new RuntimeException("RpcTimeoutException: reclaimed dead bucket");
			}

			@Override
			public Zeze.Builtin.Dbh2.Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc,
											   byte @org.jspecify.annotations.Nullable [] prefix,
											   long expectedBucketId, long expectedEpoch) {
				throw new RuntimeException("RpcTimeoutException: reclaimed dead bucket");
			}
		};
		var liveNewAgent = new Dbh2Agent(newRaft) {
			@Override
			public GetResult get(String databaseName, String tableName, Binary key,
								 long expectedBucketId, long expectedEpoch) {
				newGetCalls.incrementAndGet();
				return new GetResult(GetStatus.OK, Zeze.Serialize.ByteBuffer.Wrap(new byte[]{88}));
			}

			@Override
			public Zeze.Builtin.Dbh2.Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc,
											   byte @org.jspecify.annotations.Nullable [] prefix,
											   long expectedBucketId, long expectedEpoch) {
				var w = new Zeze.Builtin.Dbh2.Walk();
				w.Result.getKeyValues().add(new Zeze.Builtin.Dbh2.BWalkKeyValue.Data(
						new Binary(new byte[]{5}), new Binary(new byte[]{88})));
				w.Result.setBucketEnd(true);
				return w;
			}
		};

		var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir);
		var manager = new Dbh2AgentManager(Config.load(cfgXml.toString())) {
			@Override
			public MasterAgent openDatabase(String masterName, String databaseName) {
				return stubMaster;
			}

			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return raftConfig.equals(oldRaft) ? deadOldAgent : liveNewAgent;
			}
		};
		try {
			manager.putBuckets(oldTable, "127.0.0.1_11000", "db", "t1");
			var dbConf = new Config.DatabaseConf();
			dbConf.setDatabaseType(Config.DbType.Dbh2);
			dbConf.setDatabaseUrl("dbh2://127.0.0.1_11000/db");
			dbConf.setName("dbh2");
			var database = new Database(null, manager, dbConf);
			database.start();
			var table = (Database.Dbh2Table)database.openTable("t1", 1);
			table.waitReady();

			// 1. 路由未变更时，异常立即重抛不空等二次超时
			assertThrows(RuntimeException.class, () -> table.find(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{5})));
			assertEquals(1, oldGetCalls.get());

			// 2. 冷桶 Move 并回收后：find() 与 walk() 捕获死桶异常 -> 自动 reload 切换新桶并一次成功
			migrated.set(true);
			var found = table.find(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{5}));
			assertNotNull(found);
			assertEquals(88, found.Bytes[found.ReadIndex]);
			assertEquals(1, newGetCalls.get());

			// 恢复旧缓存验证 walk() 同样从死桶超时异常自愈到新桶
			var bucketsField = Dbh2AgentManager.class.getDeclaredField("buckets");
			bucketsField.setAccessible(true);
			((java.util.Map<?, ?>)bucketsField.get(manager)).clear();
			manager.putBuckets(oldTable, "127.0.0.1_11000", "db", "t1");
			var walked = new AtomicInteger();
			table.walk(null, 10, (k, v) -> {
				walked.incrementAndGet();
				return true;
			});
			assertEquals(1, walked.get(), "walkPage 遇已回收死桶超时后必须重载路由并无缝切至新桶");

			// 3. onMasterCommitServers 拦截已关闭 source，且首次从 null 绑定 activeMasterSocket 时重置版本基线
			var svc = new Zeze.Net.Service("test-on-master-cs");
			var closedOldSock = new Zeze.Net.AsyncSocket(svc) {
				@Override
				public Type getType() {
					return Type.eServerSocket;
				}

				@Override
				protected void doClose(@org.jspecify.annotations.Nullable Throwable ex, boolean gracefully) {
				}

				@Override
				public boolean Send(byte[] bytes, int offset, int length) {
					return false;
				}

				@Override
				public Zeze.Util.@org.jspecify.annotations.Nullable TimeThrottle getTimeThrottle() {
					return null;
				}

				@Override
				public java.net.@org.jspecify.annotations.Nullable SocketAddress getRemoteAddress() {
					return null;
				}
			};
			closedOldSock.close(null);
			var liveNewSock = new Zeze.Net.AsyncSocket(svc) {
				@Override
				public Type getType() {
					return Type.eServerSocket;
				}

				@Override
				protected void doClose(@org.jspecify.annotations.Nullable Throwable ex, boolean gracefully) {
				}

				@Override
				public boolean Send(byte[] bytes, int offset, int length) {
					return true;
				}

				@Override
				public Zeze.Util.@org.jspecify.annotations.Nullable TimeThrottle getTimeThrottle() {
					return null;
				}

				@Override
				public java.net.@org.jspecify.annotations.Nullable SocketAddress getRemoteAddress() {
					return null;
				}
			};
			var staleHigh = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			staleHigh.setVersion(5L);
			manager.onMasterCommitServers(closedOldSock, staleHigh);

			var restartedLow = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			restartedLow.setVersion(1L);
			restartedLow.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 29001, false));
			manager.onMasterCommitServers(liveNewSock, restartedLow);
			assertEquals(1, manager.getCommitServers().size(),
					"首次绑定活跃 Master socket 必须重置版本基线并接受重启后的低版本 v=1 列表");
			assertEquals(29001, manager.getCommitServers().get(0).getValue());

			// 4. 多桶表非首桶持续抛异常且拓扑未变时必须立即抛错，绝不退回前驱桶陷入死循环；且用户 callback 异常直接透传不触发 reload
			var splitKey = new Binary(new byte[]{50});
			var b1Meta = oldMeta.copy();
			b1Meta.setBucketId(11L);
			b1Meta.setKeyFirst(Binary.Empty);
			b1Meta.setKeyLast(splitKey);
			b1Meta.setRaftConfig(newRaft); // B1 正常返回 1 条 key={5} 后 bucketEnd=true
			var b2Meta = oldMeta.copy();
			b2Meta.setBucketId(12L);
			b2Meta.setKeyFirst(splitKey);
			b2Meta.setKeyLast(Binary.Empty);
			b2Meta.setRaftConfig(oldRaft); // B2 始终抛异常，且 Master 拓扑仍为 [B1, B2]
			var twoBucketTable = new MasterTable.Data();
			twoBucketTable.getBuckets().put(Binary.Empty, b1Meta);
			twoBucketTable.getBuckets().put(splitKey, b2Meta);

			var reloadCountTwo = new AtomicInteger();
			var twoMaster = new MasterAgent(new Config()) {
				@Override
				public MasterTable.Data getBuckets(String databaseName, String tableName) {
					reloadCountTwo.incrementAndGet();
					return twoBucketTable;
				}
			};
			manager.putBuckets(twoBucketTable, "127.0.0.1_11000", "db", "t2");
			assertThrows(RuntimeException.class,
					() -> manager.walk(twoMaster, "127.0.0.1_11000", "db", "t2", (k, v) -> true, false, null),
					"多桶表非首桶异常且拓扑未变必须立即抛出异常，严禁退回前驱桶死循环");
			assertEquals(1, reloadCountTwo.get(), "非首桶异常确认拓扑未变后应仅重载 1 次即退出");

			// 5. 用户 callback 抛出业务异常不得触发 reload，也不得被吞掉或重复回调
			var cbCalls = new AtomicInteger();
			var bizEx = assertThrows(IllegalArgumentException.class,
					() -> manager.walk(twoMaster, "127.0.0.1_11000", "db", "t2", (k, v) -> {
						cbCalls.incrementAndGet();
						throw new IllegalArgumentException("user-biz-error");
					}, false, null));
			assertEquals("user-biz-error", bizEx.getMessage());
			assertEquals(1, cbCalls.get(), "用户 callback 抛异常不得重扫重复回调");
			assertEquals(1, reloadCountTwo.get(), "用户 callback 抛异常不得触发 Master reload");
		} finally {
			manager.stop();
			deadOldAgent.close();
			liveNewAgent.close();
		}
	}
}

package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Cleanup;
import Zeze.Util.KV;
import Zeze.Util.StableHash;
import Zeze.Util.Task;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoException;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoNamespace;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import com.mongodb.connection.ClusterType;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.DeleteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.RenameCollectionOptions;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.WriteModel;
import org.bson.Document;
import org.bson.types.Binary;
import org.jspecify.annotations.Nullable;

/** MongoDB 数据库后端：collection 承载 KV 表，会话事务落库，条件写实现 Operates。 */
public class DatabaseMongoDb extends Database {
	volatile @Nullable MongoClient mongoClient;
	volatile @Nullable MongoDatabase mongoDatabase;
	private volatile @Nullable ReadConcern findReadConcern;

	public DatabaseMongoDb(@Nullable Application zeze, Config.DatabaseConf conf) {
		super(zeze, conf);
	}

	DatabaseMongoDb(@Nullable Application zeze, Config.DatabaseConf conf, MongoClient client) {
		this(zeze, conf);
		mongoClient = client;
	}

	@Override
	protected void startDatabase() {
		var conf = getConf();
		var client = mongoClient;
		if (client == null)
			client = mongoClient = MongoClients.create(conf.getDatabaseUrl());
		findReadConcern = switch (conf.getMongoFindReadConcern()) {
		case MAJORITY -> ReadConcern.MAJORITY;
		case LINEARIZABLE -> ReadConcern.LINEARIZABLE;
		};
		mongoDatabase = client.getDatabase(conf.getDatabaseName());
		setDirectOperates(conf.isDisableOperates() ? new NullOperates() : new OperatesMongoDb());
	}

	private MongoClient requireClient() {
		var client = mongoClient;
		if (client == null)
			throw new IllegalStateException("DatabaseMongoDb not started: " + getDatabaseUrl());
		return client;
	}

	private MongoDatabase requireDatabase() {
		var db = mongoDatabase;
		if (db == null)
			throw new IllegalStateException("DatabaseMongoDb not started: " + getDatabaseUrl());
		return db;
	}

	private ReadConcern requireFindReadConcern() {
		var concern = findReadConcern;
		if (concern == null)
			throw new IllegalStateException("DatabaseMongoDb not started: " + getDatabaseUrl());
		return concern;
	}

	private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
		try {
			resource.close();
		} catch (Throwable closeFailure) {
			if (failure != closeFailure)
				failure.addSuppressed(closeFailure);
		}
	}

	@Override
	public Table openTable(String name, int id) {
		return new TableMongoDb(name);
	}

	@Override
	public void renameTable(String tableOldName, String tableNewName) {
		assertGlobalLeaseValid();
		// 支持幂等重跑：源不存在而目标已存在视为上次重命名已完成，两者均不存在则报错。
		var exists = new java.util.HashSet<String>();
		var db = requireDatabase();
		for (var n : db.listCollectionNames())
			exists.add(n);
		if (!exists.contains(tableOldName)) {
			if (exists.contains(tableNewName))
				return;
			throw new IllegalStateException("renameTable: source collection not found: " + tableOldName);
		}
		var collection = db.getCollection(tableOldName);
		collection.renameCollection(new MongoNamespace(db.getName(), tableNewName),
				new RenameCollectionOptions().dropTarget(false));
	}

	@Override
	public boolean isTransientWriteConflict(Throwable e) {
		// 沿 cause 链检查 TransientTransactionError 标签或 112（WriteConflict），供上层重放事务。
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof MongoException me
					&& (me.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL) || me.getCode() == 112)) {
				return true;
			}
		}
		return false;
	}

	private volatile @Nullable MongoCollection<Document> fenceCollection;
	private final Set<String> initializedFloorDeployments = ConcurrentHashMap.newKeySet();

	@Override
	public boolean supportsLeaseFence() {
		return true;
	}

	private MongoCollection<Document> getOrCreateFenceCollection() {
		var col = fenceCollection;
		if (col != null)
			return col;
		lock();
		try {
			col = fenceCollection;
			if (col == null) {
				try {
					requireDatabase().createCollection(LeaseFence.TABLE_NAME);
				} catch (MongoCommandException e) {
					if (e.getErrorCode() != 48)
						throw e;
				}
				// ReadConcern.SNAPSHOT 由 TransactionOptions 控制，不强加到非事务点查/GC 上；强制主节点读与多数派写。
				col = requireDatabase().getCollection(LeaseFence.TABLE_NAME);
				var maj = col.withWriteConcern(WriteConcern.MAJORITY);
				if (maj != null)
					col = maj;
				var prim = col.withReadPreference(ReadPreference.primary());
				if (prim != null)
					col = prim;
				col.createIndex(Indexes.ascending("deploymentId", "permissionEpoch"));
				fenceCollection = col;
			}
			return col;
		} finally {
			unlock();
		}
	}

	private static String mongoFenceId(String deploymentId, long permissionEpoch, int slotId) {
		return deploymentId + ":" + permissionEpoch + ":" + slotId;
	}

	private static String mongoFloorId(String deploymentId) {
		return mongoFenceId(deploymentId, LeaseFence.FLOOR_SENTINEL_EPOCH, LeaseFence.FLOOR_SENTINEL_SLOT_ID);
	}

	private void ensureFloorSentinelDoc(MongoCollection<Document> col, String deploymentId) {
		if (initializedFloorDeployments.contains(deploymentId))
			return;
		var doc = new Document("_id", mongoFloorId(deploymentId))
				.append("deploymentId", deploymentId)
				.append("permissionEpoch", LeaseFence.FLOOR_SENTINEL_EPOCH)
				.append("slotId", LeaseFence.FLOOR_SENTINEL_SLOT_ID)
				.append("state", LeaseFence.STATE_FLOOR)
				.append("seq", 0L)
				.append("touch", 0L);
		try {
			col.insertOne(doc);
		} catch (MongoWriteException e) {
			if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY)
				throw e;
		}
		initializedFloorDeployments.add(deploymentId);
	}

	@Override
	public void ensureLeaseFenceTable() {
		getOrCreateFenceCollection();
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		var col = getOrCreateFenceCollection();
		ensureFloorSentinelDoc(col, deploymentId);
		var floorId = mongoFloorId(deploymentId);
		var slotDocId = mongoFenceId(deploymentId, permissionEpoch, slotId);
		var doc = new Document("_id", slotDocId)
				.append("deploymentId", deploymentId)
				.append("permissionEpoch", permissionEpoch)
				.append("slotId", slotId)
				.append("state", LeaseFence.STATE_ACTIVE)
				.append("seq", 0L);
		long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
		int attempt = 0;
		while (true) {
			attempt++;
			boolean sentinelMissing = false;
			try (var session = requireClient().startSession()) {
				session.startTransaction(TransactionOptions.builder()
						.readConcern(ReadConcern.SNAPSHOT)
						.writeConcern(WriteConcern.MAJORITY)
						.readPreference(ReadPreference.primary())
						.build());
				try {
					// 触碰底线哨兵文档（递增 touch 获取 WiredTiger 写锁），消除 SNAPSHOT 隔离下的写偏斜（与 gcRevokedFences 严格串行）
					var floorDoc = col.findOneAndUpdate(session, Filters.eq("_id", floorId), Updates.inc("touch", 1L));
					if (floorDoc == null) {
						if (session.hasActiveTransaction())
							session.abortTransaction();
						sentinelMissing = true;
					} else {
						long floor = floorDoc.getLong("seq");
						if (permissionEpoch < floor) {
							if (session.hasActiveTransaction())
								session.abortTransaction();
							throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, 0L,
									"mongo lease fence activate rejected below GC floor: deployment=" + deploymentId
											+ ", epoch=" + permissionEpoch + ", floor=" + floor);
						}
						if (col.find(session, Filters.eq("_id", slotDocId)).first() == null) {
							col.insertOne(session, doc);
						}
						session.commitTransaction();
						return;
					}
				} catch (LeaseFence.FenceRejectedException fre) {
					throw fre;
				} catch (Throwable ex) {
					try {
						if (session.hasActiveTransaction())
							session.abortTransaction();
					} catch (Throwable ignored) {
					}
					if (System.nanoTime() < deadlineNanos && isRetryableMongoRevokeError(ex)) {
						try {
							long base = Math.min(200L, 10L * Math.min(attempt, 20));
							long jitter = java.util.concurrent.ThreadLocalRandom.current().nextLong(Math.max(1L, base / 2));
							Thread.sleep(base + jitter);
						} catch (InterruptedException ie) {
							Thread.currentThread().interrupt();
							throw Task.forceThrow(ex);
						}
						continue;
					}
					throw ex;
				}
			}
			if (sentinelMissing) {
				if (System.nanoTime() >= deadlineNanos) {
					throw new IllegalStateException("mongo lease fence floor sentinel missing after retries: deployment="
							+ deploymentId + ", epoch=" + permissionEpoch + ", slot=" + slotId);
				}
				initializedFloorDeployments.remove(deploymentId);
				ensureFloorSentinelDoc(col, deploymentId);
			}
		}
	}

	@Override
	public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId, long nextSeq) {
		var col = getOrCreateFenceCollection();
		var session = ((MongoTrans)tx).getSession();
		var filter = Filters.and(
				Filters.eq("_id", mongoFenceId(deploymentId, permissionEpoch, slotId)),
				Filters.eq("state", LeaseFence.STATE_ACTIVE),
				Filters.lt("seq", nextSeq));
		var res = col.updateOne(session, filter, Updates.set("seq", nextSeq));
		if (res.getMatchedCount() != 1) {
			throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, nextSeq,
					"mongo lease fence rejected: deployment=" + deploymentId
							+ ", epoch=" + permissionEpoch + ", slot=" + slotId + ", seq=" + nextSeq);
		}
	}

	private static boolean isRetryableMongoRevokeError(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof MongoBulkWriteException mbwe) {
				if (mbwe.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)
						|| mbwe.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) {
					return true;
				}
				var errs = mbwe.getWriteErrors();
				if (!errs.isEmpty() && errs.stream().allMatch(we ->
						we.getCategory() == ErrorCategory.DUPLICATE_KEY || we.getCode() == 112)) {
					return true;
				}
			}
			if (t instanceof MongoWriteException mwe) {
				if (mwe.getError().getCategory() == ErrorCategory.DUPLICATE_KEY || mwe.getError().getCode() == 112)
					return true;
			}
			if (t instanceof MongoException me) {
				if (me.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)
						|| me.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
						|| me.getCode() == 112) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		var col = getOrCreateFenceCollection();
		var opts = new UpdateOptions().upsert(true);
		var writes = new ArrayList<WriteModel<Document>>(maxSlots);
		for (int slot = 0; slot < maxSlots; slot++) {
			writes.add(new UpdateOneModel<>(
					Filters.eq("_id", mongoFenceId(deploymentId, permissionEpoch, slot)),
					Updates.combine(
							Updates.set("state", LeaseFence.STATE_REVOKED),
							Updates.setOnInsert("deploymentId", deploymentId),
							Updates.setOnInsert("permissionEpoch", permissionEpoch),
							Updates.setOnInsert("slotId", slot),
							Updates.setOnInsert("seq", 0L)),
					opts));
		}
		// 对齐 MongoDB 默认 60s 事务寿命预算；批量持续冲突时降级为逐槽位独立事务确保落盘
		long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(65);
		int attempt = 0;
		while (true) {
			attempt++;
			try (var session = requireClient().startSession()) {
				session.startTransaction(TransactionOptions.builder()
						.readConcern(ReadConcern.SNAPSHOT)
						.writeConcern(WriteConcern.MAJORITY)
						.readPreference(ReadPreference.primary())
						.build());
				try {
					col.bulkWrite(session, writes);
					session.commitTransaction();
					return;
				} catch (Throwable ex) {
					try {
						session.abortTransaction();
					} catch (Throwable ignored) {
					}
					if (isRetryableMongoRevokeError(ex)) {
						if (attempt >= 16) {
							revokeFenceEpochPerSlot(col, deploymentId, permissionEpoch, maxSlots, deadlineNanos);
							return;
						}
						if (System.nanoTime() < deadlineNanos) {
							try {
								Thread.sleep(Math.min(200L, 15L * attempt));
							} catch (InterruptedException ie) {
								Thread.currentThread().interrupt();
								throw Task.forceThrow(ex);
							}
							continue;
						}
					}
					throw ex;
				}
			}
		}
	}

	private void revokeFenceEpochPerSlot(MongoCollection<Document> col, String deploymentId,
										 long permissionEpoch, int maxSlots, long deadlineNanos) {
		var opts = new UpdateOptions().upsert(true);
		for (int slot = 0; slot < maxSlots; slot++) {
			var filter = Filters.eq("_id", mongoFenceId(deploymentId, permissionEpoch, slot));
			var update = Updates.combine(
					Updates.set("state", LeaseFence.STATE_REVOKED),
					Updates.setOnInsert("deploymentId", deploymentId),
					Updates.setOnInsert("permissionEpoch", permissionEpoch),
					Updates.setOnInsert("slotId", slot),
					Updates.setOnInsert("seq", 0L));
			int attempt = 0;
			while (true) {
				attempt++;
				try (var session = requireClient().startSession()) {
					session.startTransaction(TransactionOptions.builder()
							.readConcern(ReadConcern.SNAPSHOT)
							.writeConcern(WriteConcern.MAJORITY)
							.readPreference(ReadPreference.primary())
							.build());
					try {
						col.updateOne(session, filter, update, opts);
						session.commitTransaction();
						break;
					} catch (Throwable ex) {
						try {
							session.abortTransaction();
						} catch (Throwable ignored) {
						}
						if (isRetryableMongoRevokeError(ex) && System.nanoTime() < deadlineNanos) {
							try {
								Thread.sleep(Math.min(200L, 15L * attempt));
							} catch (InterruptedException ie) {
								Thread.currentThread().interrupt();
								throw Task.forceThrow(ex);
							}
							continue;
						}
						throw ex;
					}
				}
			}
		}
	}

	@Override
	public void gcRevokedFences(String deploymentId, long minActiveEpoch) {
		try {
			var col = getOrCreateFenceCollection();
			// 先以 MAJORITY 写关注原子推进单调底线哨兵，再物理删除旧墓碑
			col.updateOne(
					Filters.eq("_id", mongoFloorId(deploymentId)),
					Updates.combine(
							Updates.max("seq", minActiveEpoch),
							Updates.setOnInsert("deploymentId", deploymentId),
							Updates.setOnInsert("permissionEpoch", LeaseFence.FLOOR_SENTINEL_EPOCH),
							Updates.setOnInsert("slotId", LeaseFence.FLOOR_SENTINEL_SLOT_ID),
							Updates.setOnInsert("state", LeaseFence.STATE_FLOOR),
							Updates.setOnInsert("touch", 0L)),
					new UpdateOptions().upsert(true));
			initializedFloorDeployments.add(deploymentId);
			col.deleteMany(Filters.and(
					Filters.eq("deploymentId", deploymentId),
					Filters.gt("permissionEpoch", LeaseFence.FLOOR_SENTINEL_EPOCH),
					Filters.lt("permissionEpoch", minActiveEpoch)));
		} catch (Throwable e) {
			logger.warn("mongo gcRevokedFences failed: deployment={}, minActiveEpoch={}", deploymentId, minActiveEpoch, e);
		}
	}

	@Override
	public Transaction beginTransaction() {
		var session = requireClient().startSession();
		try {
			return new MongoTrans(session);
		} catch (Throwable failure) {
			closeAfterFailure(session, failure);
			throw failure;
		}
	}

	@Override
	protected void closeDatabase(Cleanup errors) {
		var client = mongoClient;
		mongoClient = null;
		mongoDatabase = null;
		findReadConcern = null;
		if (client != null)
			errors.run(client::close);
	}

	// 多数派失联或分区旧 Primary 下 LINEARIZABLE 读会阻塞，设置服务端上限避免驱动默认 socketTimeoutMS=0 无限挂死
	private static final long POINT_READ_MAX_TIME_MS = 5_000L;

	private boolean supportsLinearizableRead() {
		var desc = requireClient().getClusterDescription();
		return desc != null && (desc.getType() == ClusterType.REPLICA_SET
				|| desc.getType() == ClusterType.SHARDED
				|| desc.getType() == ClusterType.LOAD_BALANCED);
	}

	private class OperatesMongoDb implements Operates {
		private final TableMongoDb dataWithVersion;
		private final MongoCollection<Document> controlCollection;

		public OperatesMongoDb() {
			var schemaTableName = "Zeze_OperatesMongoDb_Schemas";
			dataWithVersion = (TableMongoDb)openTable(schemaTableName, StableHash.hash32(schemaTableName));
			// 控制面 CAS 强制多数派写与主节点读，杜绝 w=1 故障回滚或 secondaryPreferred 读到滞后从库
			var col = dataWithVersion.collection;
			var maj = col.withWriteConcern(WriteConcern.MAJORITY);
			if (maj != null)
				col = maj;
			var prim = col.withReadPreference(ReadPreference.primary());
			if (prim != null)
				col = prim;
			controlCollection = col;
		}

		private MongoCollection<Document> readControlCollection() {
			// 副本集/分片/负载均衡集群强制 LINEARIZABLE 读：防分区旧 Primary 在退位前返回陈旧 globalTerm 触发读租约脑裂
			if (supportsLinearizableRead()) {
				var lin = controlCollection.withReadConcern(ReadConcern.LINEARIZABLE);
				if (lin != null)
					return lin;
			}
			return controlCollection;
		}

		private @Nullable ByteBuffer findControlData(ByteBuffer key) {
			var iterable = readControlCollection().find(Filters.eq("_id", key.CopyIf()));
			if (supportsLinearizableRead()) {
				var timed = iterable.maxTime(POINT_READ_MAX_TIME_MS, TimeUnit.MILLISECONDS);
				if (timed != null)
					iterable = timed;
			}
			var doc = iterable.first();
			if (doc == null)
				return null;
			var valueBinary = doc.get("value", Binary.class);
			return valueBinary != null ? ByteBuffer.Wrap(valueBinary.getData()) : null;
		}

		@Override
		public void setInUse(int localId, String global) {

		}

		@Override
		public int clearInUse(int localId, String global) {
			return 0;
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data,
																	long version) {
			// 单文档原子条件写（按完整旧值匹配或 insertOne），不依赖副本集事务，冲突返回 false 供上层重试。
			var keyBytes = key.CopyIf();
			var oldValue = findControlData(key);
			var oldBytes = oldValue != null ? oldValue.CopyIf() : null;
			if (oldBytes != null && DataWithVersion.decode(oldBytes).version != version)
				return KV.create(version, false);

			var dv = new DataWithVersion();
			var newVersion = version + 1;
			dv.version = newVersion;
			dv.data = data;
			var value = ByteBuffer.Allocate(5 + 9 + dv.data.size());
			dv.encode(value);
			var newDoc = new Document("_id", new Binary(keyBytes)).append("value", new Binary(value.CopyIf()));
			if (oldBytes != null) {
				// 仅当文档仍等于读取时的旧值才替换；并发被修改/删除时 matched 为 0。
				var result = controlCollection.replaceOne(
						Filters.and(Filters.eq("_id", keyBytes), Filters.eq("value", new Binary(oldBytes))), newDoc);
				return result.getMatchedCount() > 0
						? KV.create(newVersion, true)
						: KV.create(version, false); // 并发被修改：调用方(schemasCompatible)重读重试。
			}
			try {
				controlCollection.insertOne(newDoc);
				return KV.create(newVersion, true);
			} catch (MongoWriteException e) {
				if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY)
					return KV.create(version, false); // 并发插入：调用方(schemasCompatible)重读重试。
				throw e;
			}
		}

		@Override
		public DataWithVersion getDataWithVersion(ByteBuffer key) {
			var result = new DataWithVersion();
			var bb = findControlData(key);
			if (bb != null)
				result.decode(bb);
			return result;
		}
	}

	@SuppressWarnings("ClassCanBeRecord")
	public static class MongoTrans implements Transaction {
		private final ClientSession session;

		public MongoTrans(ClientSession session) {
			this.session = session;
			session.startTransaction(TransactionOptions.builder()
					.readConcern(ReadConcern.SNAPSHOT)
					.writeConcern(WriteConcern.MAJORITY)
					.readPreference(ReadPreference.primary())
					.build());
		}

		public ClientSession getSession() {
			return session;
		}

		@Override
		public void commit() {
			session.commitTransaction();
		}

		@Override
		public void rollback() {
			if (session.hasActiveTransaction())
				session.abortTransaction();
		}

		@Override
		public void close() throws Exception {
			session.close();
		}
	}

	public static byte [] getByteArray(Document doc, String fieldName) {
		Object value = doc.get(fieldName);
		return switch (value) {
			case null -> throw new NullPointerException(fieldName + " is null");
			case byte[] bytes -> bytes;
			case Binary binary -> binary.getData();
			default ->
					throw new ClassCastException("field '" + fieldName + "' type " + value.getClass() + " cast to byte[]");
		};
	}

	public final class TableMongoDb extends AbstractKVTable {
		private final String name;
		private final MongoCollection<Document> collection;
		private final boolean isNew;
		private volatile boolean dropped;

		public TableMongoDb(String name) {
			this.name = name;
			var isNew = true;
			try {
				requireDatabase().createCollection(name);
			} catch (MongoCommandException e) {
				if (e.getErrorCode() == 48)
					isNew = false; // collection 已经存在。
				else
					throw e;
			}
			this.isNew = isNew;
			var col = requireDatabase().getCollection(name);
			var prim = col.withReadPreference(ReadPreference.primary());
			this.collection = prim != null ? prim : col;
		}

		private MongoCollection<Document> readCollection(ReadConcern concern) {
			if (supportsLinearizableRead()) {
				var col = collection.withReadConcern(concern);
				if (col != null)
					return col;
			}
			return collection;
		}

		private MongoCollection<Document> majorityReadCollection() {
			return readCollection(ReadConcern.MAJORITY);
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			if (dropped)
				return null;

			var filter = Filters.eq("_id", key.CopyIf());
			var iterable = readCollection(requireFindReadConcern()).find(filter);
			if (supportsLinearizableRead()) {
				var timed = iterable.maxTime(POINT_READ_MAX_TIME_MS, TimeUnit.MILLISECONDS);
				if (timed != null)
					iterable = timed;
			}
			var doc = iterable.first();
			if (doc == null)
				return null;
			var valueBinary = doc.get("value", Binary.class);
			if (valueBinary == null)
				return null;
			return ByteBuffer.Wrap(valueBinary.getData());
		}

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			if (dropped)
				return;

			checkKvKeyLength(name, key);
			var txn = (MongoTrans)t;

			var keyBytes = key.CopyIf();
			var doc = new Document("_id", new Binary(keyBytes)).append("value", new Binary(value.CopyIf()));
			var result = collection.replaceOne(txn.getSession(),
					Filters.eq("_id", keyBytes), doc, new ReplaceOptions().upsert(true));
			var success = result.getMatchedCount() > 0 || result.getUpsertedId() != null;
			if (!success)
				throw new RuntimeException("replaceOne error");
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			if (dropped)
				return;

			var txn = (MongoTrans)t;
			var filter = new Document("_id", new Binary(key.CopyIf()));
			var options = new DeleteOptions();
			collection.deleteOne(txn.getSession(), filter, options); // skip not exist.
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			if (dropped)
				return 0;
			var iterable = majorityReadCollection().find();
			// 注意：BSON BinData 按长度→子类型→字节排序，变长 key 下与纯字节字典序不同。
			iterable.sort(Sorts.ascending("_id"));
			long countWalked = 0;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					var value = getByteArray(document, "value");
					countWalked++;
					if (!callback.handle(key, value))
						break;
				}
			}
			return countWalked;
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			if (dropped)
				return 0;
			var iterable = majorityReadCollection().find();
			iterable.projection(Projections.include("_id"));
			iterable.sort(Sorts.ascending("_id"));
			long countWalked = 0;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					countWalked++;
					if (!callback.handle(key))
						break;
				}
			}
			return countWalked;
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			if (dropped)
				return 0;
			var iterable = majorityReadCollection().find();
			iterable.sort(Sorts.descending("_id"));
			long countWalked = 0;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					var value = getByteArray(document, "value");
					countWalked++;
					if (!callback.handle(key, value))
						break;
				}
			}
			return countWalked;
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			if (dropped)
				return 0;
			var iterable = majorityReadCollection().find();
			iterable.projection(Projections.include("_id"));
			iterable.sort(Sorts.descending("_id"));
			long countWalked = 0;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					countWalked++;
					if (!callback.handle(key))
						break;
				}
			}
			return countWalked;
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
										 TableWalkHandleRaw callback) throws Exception {
			if (dropped)
				return null;
			if (proposeLimit <= 0) // mongo 驱动 limit(0) 表示"不限制"，必须防护，否则一次调用扫全表
				return null;

			var start = exclusiveStartKey != null ? exclusiveStartKey.CopyIf() : null;
			var readCol = majorityReadCollection();
			var iterable = start == null ? readCol.find() : readCol.find(Filters.gt("_id", start));
			iterable.limit(proposeLimit);
			iterable.sort(Sorts.ascending("_id"));
			byte[] lastKey = null;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					var value = getByteArray(document, "value");
					lastKey = key;
					if (!callback.handle(key, value))
						break;
				}
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
											TableWalkKeyRaw callback) throws Exception {
			if (dropped)
				return null;
			if (proposeLimit <= 0)
				return null;

			var start = exclusiveStartKey != null ? exclusiveStartKey.CopyIf() : null;
			var readCol = majorityReadCollection();
			var iterable = start == null ? readCol.find() : readCol.find(Filters.gt("_id", start));
			iterable.projection(Projections.include("_id"));
			iterable.sort(Sorts.ascending("_id"));
			iterable.limit(proposeLimit);
			byte[] lastKey = null;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					lastKey = key;
					if (!callback.handle(key))
						break;
				}
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
											 TableWalkHandleRaw callback) throws Exception {
			if (dropped)
				return null;
			if (proposeLimit <= 0)
				return null;

			var start = exclusiveStartKey != null ? exclusiveStartKey.CopyIf() : null;
			var readCol = majorityReadCollection();
			var iterable = start == null ? readCol.find() : readCol.find(Filters.lt("_id", start));
			iterable.limit(proposeLimit);
			iterable.sort(Sorts.descending("_id"));
			byte[] lastKey = null;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					var value = getByteArray(document, "value");
					lastKey = key;
					if (!callback.handle(key, value))
						break;
				}
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
												TableWalkKeyRaw callback) throws Exception {
			if (dropped)
				return null;
			if (proposeLimit <= 0)
				return null;

			var start = exclusiveStartKey != null ? exclusiveStartKey.CopyIf() : null;
			var readCol = majorityReadCollection();
			var iterable = start == null ? readCol.find() : readCol.find(Filters.lt("_id", start));
			iterable.projection(Projections.include("_id"));
			iterable.sort(Sorts.descending("_id"));
			iterable.limit(proposeLimit);
			byte[] lastKey = null;
			try (var cursor = iterable.iterator()) {
				while (cursor.hasNext()) {
					var document = cursor.next();
					var key = getByteArray(document, "_id");
					lastKey = key;
					if (!callback.handle(key))
						break;
				}
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean isNew() {
			return isNew;
		}

		@Override
		public Database getDatabase() {
			return DatabaseMongoDb.this;
		}

		@Override
		public void close() {
		}

		@Override
		public boolean isDropped() {
			return dropped;
		}

		@Override
		public void drop() {
			assertGlobalLeaseValid();
			if (dropped)
				return;
			try {
				dropped = true; // setup flag before real drop();
				collection.drop();
			} catch (Exception e) {
				dropped = false; // rollback;
				throw Task.forceThrow(e);
			}
		}

		@Override
		public long getSize() {
			return majorityReadCollection().countDocuments();
		}

		@Override
		public long getSizeApproximation() {
			return collection.estimatedDocumentCount();
		}
	}
}

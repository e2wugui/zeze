package Zeze.Dbh2.Master;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import org.jspecify.annotations.Nullable;

/**
 * Master 侧单表权威元数据：互不重叠的有序桶区间、每桶至多一个在途迁移及已提交迁移历史。
 */
public class MasterTable {
	public static final class ActiveMigration {
		public final BMigrationPlan.Data plan;
		public final long createTimeMs;

		public ActiveMigration(BMigrationPlan.Data plan, long createTimeMs) {
			this.plan = plan;
			this.createTimeMs = createTimeMs;
		}
	}

	public static class Data extends ReentrantLock implements Serializable {
		private static final int MAX_COMMITTED_MIGRATIONS = 256;

		final TreeMap<Binary, BBucketMeta.Data> buckets = new TreeMap<>(); // key 为 meta.keyFirst
		volatile boolean created = false;
		// key 为 sourceBucketId：每桶严格至多一个在途迁移，随主表同批落盘
		final HashMap<Long, ActiveMigration> activeMigrations = new HashMap<>();
		// 有界 FIFO 已提交迁移记录（key 为 migrationId），供源桶换主/重启后 QueryMigration 精确收敛
		final LinkedHashMap<Long, BMigrationPlan.Data> committedMigrations = new LinkedHashMap<>();

		public Collection<BBucketMeta.Data> buckets() {
			return buckets.values();
		}

		public TreeMap<Binary, BBucketMeta.Data> getBuckets() {
			return buckets;
		}

		public BBucketMeta.@Nullable Data findByBucketId(long bucketId) {
			for (var b : buckets.values()) {
				if (b.getBucketId() == bucketId)
					return b;
			}
			return null;
		}

		void recordCommittedMigration(BMigrationPlan.Data plan) {
			committedMigrations.put(plan.getMigrationId(), plan);
			while (committedMigrations.size() > MAX_COMMITTED_MIGRATIONS) {
				var oldest = committedMigrations.keySet().iterator().next();
				committedMigrations.remove(oldest);
			}
		}

		// 持锁深拷贝快照（仅包含路由所需 buckets，供 GetBuckets/CreateTable RPC 安全序列化）
		public Data snapshot() {
			lock();
			try {
				var copy = new Data();
				copy.created = created;
				for (var e : buckets.entrySet())
					copy.buckets.put(e.getKey(), e.getValue().copy());
				return copy;
			} finally {
				unlock();
			}
		}

		// 持锁快照全部需要 Manager 恢复的桶（主表桶 + 在途迁移目标桶）
		public java.util.ArrayList<BBucketMeta.Data> snapshotAllBucketsIncludingMigrating() {
			lock();
			try {
				var list = new java.util.ArrayList<BBucketMeta.Data>(buckets.size() + activeMigrations.size());
				for (var b : buckets.values())
					list.add(b.copy());
				for (var m : activeMigrations.values())
					list.add(m.plan.getTargetBucket().copy());
				return list;
			} finally {
				unlock();
			}
		}

		// 持锁 floor 查找；空表或小于首桶起始键时返回 null
		public BBucketMeta.@Nullable Data locate(Binary key) {
			lock();
			try {
				var lower = buckets.floorEntry(key);
				return null != lower ? lower.getValue() : null;
			} finally {
				unlock();
			}
		}

		// 持锁返回独立快照拷贝（单次加锁消除 TOCTOU）；无前驱桶时从 key 起向后覆盖全表
		public SortedMap<Binary, BBucketMeta.Data> tailMap(Binary key) {
			lock();
			try {
				var lower = buckets.floorEntry(key);
				var fromKey = null != lower ? lower.getKey() : key;
				return new TreeMap<>(buckets.tailMap(fromKey));
			} finally {
				unlock();
			}
		}

		@Override
		public String toString() {
			return buckets.values().toString();
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteBool(created);
			bb.WriteUInt(buckets.size());
			for (var e : buckets.entrySet()) {
				bb.WriteBinary(e.getKey());
				e.getValue().encode(bb);
			}
		}

		@Override
		public void decode(IByteBuffer bb) {
			created = bb.ReadBool();
			buckets.clear();
			for (var size = bb.ReadUInt(); size > 0; --size) {
				var key = bb.ReadBinary();
				var value = new BBucketMeta.Data();
				value.decode(bb);
				buckets.put(key, value);
			}
		}

		public ByteBuffer encode() {
			var bb = ByteBuffer.Allocate();
			encode(bb);
			return bb;
		}

		// RocksDB 完整持久化编码（包含 activeMigrations 与 committedMigrations，原子写入单条记录）
		ByteBuffer encodeForRocks() {
			var bb = ByteBuffer.Allocate();
			encode(bb);
			bb.WriteUInt(activeMigrations.size());
			for (var e : activeMigrations.entrySet()) {
				bb.WriteLong(e.getKey());
				bb.WriteLong(e.getValue().createTimeMs);
				e.getValue().plan.encode(bb);
			}
			bb.WriteUInt(committedMigrations.size());
			for (var e : committedMigrations.entrySet()) {
				bb.WriteLong(e.getKey());
				e.getValue().encode(bb);
			}
			return bb;
		}

		void decodeFromRocks(IByteBuffer bb) {
			decode(bb);
			activeMigrations.clear();
			committedMigrations.clear();
			if (bb.size() <= 0)
				return;
			for (var size = bb.ReadUInt(); size > 0; --size) {
				var sourceBucketId = bb.ReadLong();
				var createTimeMs = bb.ReadLong();
				var plan = new BMigrationPlan.Data();
				plan.decode(bb);
				activeMigrations.put(sourceBucketId, new ActiveMigration(plan, createTimeMs));
			}
			if (bb.size() <= 0)
				return;
			for (var size = bb.ReadUInt(); size > 0; --size) {
				var migrationId = bb.ReadLong();
				var plan = new BMigrationPlan.Data();
				plan.decode(bb);
				committedMigrations.put(migrationId, plan);
			}
		}
	}
}

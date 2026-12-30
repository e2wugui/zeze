package Zeze.Dbh2.Master;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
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
		private static final int MAX_CATCH_UP_ATTEMPTS = 2;

		public final BMigrationPlan.Data plan;
		public final long createTimeMs;
		// 单调时钟起点：运行期与重启恢复均使用 nanoTime 判定超时，免疫 NTP 墙钟跳变
		public final long createTimeNanos;
		// 只在表锁内访问，不随表持久化。Master 重启后重新给予完整的无进展宽限期。
		long lastProgressNanos;
		private long importFenceToken;
		private long progressSeq;
		private long maxProgressSeq;
		private int catchUpAttempts;

		public ActiveMigration(BMigrationPlan.Data plan, long createTimeMs) {
			this.plan = plan;
			this.createTimeMs = createTimeMs;
			this.createTimeNanos = System.nanoTime();
			lastProgressNanos = createTimeNanos;
		}

		void reportProgress(long token, long seq) {
			if (token <= 0 || seq <= 0 || token < importFenceToken
					|| (token == importFenceToken && seq <= progressSeq))
				return;
			// 换主或失败重导时允许两次从头追赶。同一尝试只计一次，严格突破历史最高批次后重置。
			if (seq > maxProgressSeq) {
				maxProgressSeq = seq;
				catchUpAttempts = 0;
			} else if (token > importFenceToken && catchUpAttempts <= MAX_CATCH_UP_ATTEMPTS)
				catchUpAttempts++;
			// 耗尽机会后仍推进代次和序号，拒绝旧尝试的迟到报告。
			importFenceToken = token;
			progressSeq = seq;
			if (catchUpAttempts <= MAX_CATCH_UP_ATTEMPTS)
				lastProgressNanos = System.nanoTime();
		}
	}

	public static class Data extends ReentrantLock implements Serializable {
		final TreeMap<Binary, BBucketMeta.Data> buckets = new TreeMap<>(); // key 为 meta.keyFirst
		volatile boolean created = false;
		// key 为 sourceBucketId：每桶严格至多一个在途迁移，随主表同批落盘
		final HashMap<Long, ActiveMigration> activeMigrations = new HashMap<>();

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

		record ManagerRaft(String raftConfig, String raftName) {
		}

		// 表锁内只保留当前 Manager 所需的不可变字符串，配置替换和去重在锁外执行。
		ArrayList<ManagerRaft> snapshotManagerRafts(String managerHostPort) {
			lock();
			try {
				var result = new ArrayList<ManagerRaft>();
				for (var bucket : buckets.values())
					collectManagerRaft(result, bucket, managerHostPort);
				for (var migration : activeMigrations.values())
					collectManagerRaft(result, migration.plan.getTargetBucket(), managerHostPort);
				return result;
			} finally {
				unlock();
			}
		}

		private static void collectManagerRaft(ArrayList<ManagerRaft> result, BBucketMeta.Data bucket,
											   String managerHostPort) {
			var raftName = bucket.getHost2Raft().get(managerHostPort);
			if (raftName != null)
				result.add(new ManagerRaft(bucket.getRaftConfig(), raftName));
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

		// RocksDB 完整持久化编码（包含 buckets 与 activeMigrations，原子写入单条记录）
		ByteBuffer encodeForRocks() {
			var bb = ByteBuffer.Allocate();
			encode(bb);
			bb.WriteUInt(activeMigrations.size());
			for (var e : activeMigrations.entrySet()) {
				bb.WriteLong(e.getKey());
				bb.WriteLong(e.getValue().createTimeMs);
				e.getValue().plan.encode(bb);
			}
			return bb;
		}

		void decodeFromRocks(IByteBuffer bb, long restartNowMs) {
			decode(bb);
			activeMigrations.clear();
			if (bb.size() <= 0)
				return;
			for (var size = bb.ReadUInt(); size > 0; --size) {
				var sourceBucketId = bb.ReadLong();
				var createTimeMs = bb.ReadLong();
				var plan = new BMigrationPlan.Data();
				plan.decode(bb);
				// Master 重启后为在途迁移赋予重新计时的单调宽限起点（钳制历史异常墙钟），避免误杀健康迁移或永不超时
				activeMigrations.put(sourceBucketId, new ActiveMigration(plan, restartNowMs));
			}
		}
	}
}

package Zeze.Dbh2;

import java.io.Closeable;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;

/**
 * Dbh2 桶内 2PC 事务：构造时按 batch 键获取 Lockey，支持 prepare/commit/undo 落盘（无墓碑复活中间态）。
 */
public class Dbh2Transaction implements Closeable {
	// key=Lockey, value=true(排他锁)/false(共享读锁)
	private final HashMap<Lockey, Boolean> locks = new HashMap<>();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final BBatch.Data batch;
	private final long createTime = System.currentTimeMillis();
	private final long createNanos = System.nanoTime();

	public BBatch.Data getBatch() {
		return batch;
	}

	@Override
	public String toString() {
		return batch.getQueryIp() + "_" + batch.getQueryPort();
	}

	public String getQueryIp() {
		return batch.getQueryIp();
	}

	public int getQueryPort() {
		return batch.getQueryPort();
	}

	public long getCreateTime() {
		return createTime;
	}

	public long elapsedMillis() {
		return (System.nanoTime() - createNanos) / 1_000_000L;
	}

	static byte[] transBlobKey(long tid) {
		var bb = ByteBuffer.Allocate(9);
		bb.WriteLong(tid);
		return bb.Copy();
	}

	public Dbh2Transaction(@Nullable Dbh2 dbh2, BBatch.Data batch) {
		this.batch = batch;
		if (dbh2 == null)
			return;
		try {
			// 先锁定 fenceGuards 键：eFenceCheckFloor 取共享读锁，其余全部取排他写锁
			for (var ge : batch.getFenceGuards().entrySet()) {
				boolean shared = ge.getValue() == AbstractDbh2.eFenceCheckFloor
						&& !batch.getDeletes().contains(ge.getKey());
				if (shared)
					acquireShared(dbh2, ge.getKey());
				else
					acquireExclusive(dbh2, ge.getKey());
			}
			for (var put : batch.getPuts().entrySet())
				acquireExclusive(dbh2, put.getKey());
			for (var del : batch.getDeletes())
				acquireExclusive(dbh2, del);
		} catch (RuntimeException e) {
			close();
			throw e;
		}
	}

	private void acquireShared(Dbh2 dbh2, Binary key) {
		var lock = dbh2.getLocks().get(key);
		if (null != locks.putIfAbsent(lock, Boolean.FALSE))
			return;
		boolean acquired = false;
		try {
			lock.lockShared();
			acquired = true;
		} finally {
			if (!acquired)
				locks.remove(lock);
		}
	}

	private void acquireExclusive(Dbh2 dbh2, Binary key) {
		var lock = dbh2.getLocks().get(key);
		if (null != locks.putIfAbsent(lock, Boolean.TRUE))
			return;
		boolean acquired = false;
		try {
			lock.lock();
			acquired = true;
		} finally {
			if (!acquired)
				locks.remove(lock);
		}
	}

	public void prepareBatch(Bucket bucket) throws RocksDBException {
		var value = ByteBuffer.encode(batch);
		var tidBytes = transBlobKey(batch.getTid());
		bucket.put(bucket.getTrans(), tidBytes, 0, tidBytes.length, value.Bytes, value.ReadIndex, value.WriteIndex);
	}

	public void undoBatch(Bucket bucket) throws RocksDBException {
		var tidBytes = transBlobKey(batch.getTid());
		if (bucket.isApplying()) {
			bucket.delete(bucket.getTrans(), tidBytes);
			return;
		}
		bucket.getTrans().delete(bucket.getWriteOptions(), tidBytes);
	}

	public void commitBatch(Bucket bucket) throws RocksDBException {
		if (bucket.isApplying()) {
			writeCommit(bucket, bucket.getBatch());
			return;
		}
		try (var b = bucket.getDb().newBatch()) {
			writeCommit(bucket, b);
			b.commit(bucket.getWriteOptions());
		}
	}

	private void writeCommit(Bucket bucket, RocksDatabase.Batch b) throws RocksDBException {
		for (var put : batch.getPuts().entrySet())
			bucket.getData().put(b, put.getKey(), put.getValue());
		for (var del : batch.getDeletes())
			bucket.getData().delete(b, del);
		var tidBytes = transBlobKey(batch.getTid());
		bucket.getTrans().delete(b, tidBytes, 0, tidBytes.length);
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		for (var e : locks.entrySet()) {
			if (Boolean.TRUE.equals(e.getValue()))
				e.getKey().unlock();
			else
				e.getKey().unlockShared();
		}
		locks.clear();
	}
}

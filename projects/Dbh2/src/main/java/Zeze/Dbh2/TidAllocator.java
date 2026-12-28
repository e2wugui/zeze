package Zeze.Dbh2;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Raft.RaftRetryException;
import org.jspecify.annotations.Nullable;

/**
 * 事务 Tid 分配器：在 Raft 日志分配的区间内本地发号，号段严格绑定任期防止换主复用冲突。
 */
public class TidAllocator extends ReentrantLock {
	private volatile @Nullable Range range; // 仅由当前 Leader 在 raft apply 发布，stepDown/close 清空
	private static final int ALLOCATE_COUNT_MIN = 64;
	private static final int ALLOCATE_COUNT_MAX = 1024 * 1024;
	private int allocateCount = ALLOCATE_COUNT_MIN;
	private long lastAllocateTime = System.currentTimeMillis();

	private void calcAllocateCount() {
		var now = System.currentTimeMillis();
		var diff = now - lastAllocateTime;
		lastAllocateTime = now;
		long newCount = allocateCount;
		if (diff < 30 * 1000)
			newCount <<= 1;
		else if (diff > 120 * 1000)
			newCount >>= 1;
		else
			return;
		allocateCount = Math.clamp(newCount, ALLOCATE_COUNT_MIN, ALLOCATE_COUNT_MAX);
	}

	public long next(Dbh2StateMachine stateMachine) {
		var raft = Objects.requireNonNull(stateMachine.getRaft(), "raft is null");
		while (true) {
			if (!raft.isWorkingLeader())
				throw new RaftRetryException("TidAllocator: not working leader");
			var term = raft.getLogSequence().getTerm();
			var localRange = range;
			if (localRange != null && localRange.term == term) {
				var next = localRange.tryNextId();
				if (next != 0)
					return next;
			}
			lock();
			try {
				if (!raft.isWorkingLeader())
					throw new RaftRetryException("TidAllocator: not working leader");
				term = raft.getLogSequence().getTerm();
				var curRange = range;
				//noinspection NumberEquality
				if (curRange != localRange && curRange != null && curRange.term == term)
					continue; // 可能有并发的同任期分配已经完成。

				calcAllocateCount();
				var log = new LogAllocateTid(allocateCount);
				raft.appendLog(log, null, term);
				// log.apply 里面会按本任期生成新的 Range。
			} finally {
				unlock();
			}
		}
	}

	void setRange(long term, long start, long end) {
		this.range = new Range(term, start, end);
	}

	void clearRange() {
		this.range = null;
	}

	public boolean hasRangeForTerm(long term) {
		var r = range;
		return r != null && r.term == term;
	}

	private static final class Range extends AtomicLong {
		private final long term;
		private final long max;

		public long tryNextId() {
			var nextId = incrementAndGet(); // 可能会超过max,但通常不会超出很多,更不可能溢出long最大值
			return nextId <= max ? nextId : 0;
		}

		// 分配范围: [start+1,end]
		public Range(long term, long start, long end) {
			super(start);
			this.term = term;
			max = end;
		}
	}
}

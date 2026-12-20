package Zeze.Util;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 本地通过 CAS 递增发号，号段耗尽时向代理申请新号段。
 */
public final class AutoKey extends FastLock {
	public static final int ALLOCATE_COUNT_MAX = 1024 * 1024;

	private final String name;
	private final IAutoKeyAgent agent;
	private final AtomicLong current = new AtomicLong();
	private volatile long end;

	public AutoKey(String name, IAutoKeyAgent agent) {
		this.name = name;
		this.agent = agent;
	}

	public String getName() {
		return name;
	}

	public IAutoKeyAgent getAgent() {
		return agent;
	}

	public long getCurrent() {
		return current.get();
	}

	private final TimeAdaptedFund fund = TimeAdaptedFund.getDefaultFund();

	public long next() {
		for (; ; ) {
			var id = current.get();
			var idEnd = end;
			if (id < idEnd) {
				if (current.compareAndSet(id, id + 1))
					return id;
				continue;
			}

			lock();
			try {
				if (idEnd == end) {
					var allocateCount = fund.next(ALLOCATE_COUNT_MAX);
					agent.allocate(this, allocateCount);
				}
			} finally {
				unlock();
			}
		}
	}

	/** 仅供代理在 allocate 回调中安装新号段。 */
	public void setCurrentAndCount(long current, int count) {
		if (!isHeldExclusively())
			throw new IllegalMonitorStateException();
		if (count <= 0)
			throw new IllegalStateException("count = " + count);
		end = Long.MIN_VALUE; // 确保赋值新的current和end之前不会并发分配
		this.current.set(current);
		end = current + count;
	}
}

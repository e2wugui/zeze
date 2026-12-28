package Zeze.Dbh2;

import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Net.Binary;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 事务记录键锁：无线程归属耦合（跨 prepare 与 commit/undo apply 释放），
 * 支持排他写锁（state=-1）与共享读锁（state>0，供 _ZezeLeaseFence_ floor 哨兵并发校验）。
 */
public class Lockey implements Zeze.Util.Lockey<Lockey> {
	private final Binary key;
	// 0=空闲, -1=排他锁, >0=共享读锁计数
	private @Nullable AtomicInteger state;

	public Lockey(Binary key) {
		this.key = key;
	}

	public Binary getKey() {
		return key;
	}

	@Override
	public Lockey alloc() {
		this.state = new AtomicInteger(0);
		return this;
	}

	/** 获取排他写锁（2PC 始终强制串行互斥）。 */
	public void lock() {
		var s = state;
		if (s == null)
			throw new IllegalStateException("Lockey not allocated");
		if (!s.compareAndSet(0, -1))
			throw new RuntimeException("lock timeout");
	}

	/** 共享读锁：允许多并发 activateFenceSlot 同时校验 floor 哨兵，仅与 eFenceAdvanceFloor 排他写锁互斥。 */
	public void lockShared() {
		var s = state;
		if (s == null)
			throw new IllegalStateException("Lockey not allocated");
		while (true) {
			int cur = s.get();
			if (cur < 0 || cur == Integer.MAX_VALUE)
				throw new RuntimeException("lock timeout");
			if (s.compareAndSet(cur, cur + 1))
				return;
		}
	}

	public void unlock() {
		var s = state;
		if (s != null)
			s.compareAndSet(-1, 0);
	}

	public void unlockShared() {
		var s = state;
		if (s != null) {
			while (true) {
				int cur = s.get();
				if (cur <= 0)
					return;
				if (s.compareAndSet(cur, cur - 1))
					return;
			}
		}
	}

	@Override
	public int compareTo(Lockey o) {
		return key.compareTo(o.key);
	}

	@Override
	public int hashCode() {
		return key.hashCode();
	}

	@Override
	public boolean equals(@Nullable Object obj) {
		if (this == obj)
			return true;
		return obj instanceof Lockey && key.equals(((Lockey)obj).key);
	}
}

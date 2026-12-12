package Zeze.Util;


/** 时间自适应配额：按消费间隔对配额倍增或减半（用于 PersistentAtomicLong 按块预分配）。 */
public class TimeAdaptedFund {
	private final int fundMin;
	private final int doublyMs;
	private final int halveMs;

	private int fund;
	private long lastTime = System.currentTimeMillis();

	public TimeAdaptedFund(int fundMin, int doublyMs, int halveMs) {
		this.fundMin = fundMin;
		this.doublyMs = doublyMs;
		this.halveMs = halveMs;
		this.fund = fundMin;
	}

	/**
	 * 返回默认配置的实例。
	 *
	 * @return 一个新的实例
	 */
	public static TimeAdaptedFund getDefaultFund() {
		return new TimeAdaptedFund(16, 30_000, 120_000);
	}

	public int next() {
		return next(Integer.MAX_VALUE);
	}

	/** 同时限制返回值和后续调整的基数，避免饱和后减半仍超过协议上限。 */
	public int next(int max) {
		if (max < fundMin)
			throw new IllegalArgumentException("max < fundMin");
		var now = System.currentTimeMillis();
		var diff = now - lastTime;
		lastTime = now;
		if (diff < doublyMs && fund <= Integer.MAX_VALUE / 2)
			fund <<= 1;
		else if (diff > halveMs)
			fund = Math.max(fund >> 1, fundMin);
		fund = Math.min(fund, max);
		return fund;
	}

	public int get() {
		return fund;
	}
}

package Zeze.Raft;

/**
 * 可重试的 Raft 异常：捕获方应按重试语义处理（重新发起或等待重发）。
 * {@link #isDefinitelyNotCommitted()} 区分“日志确定未入库或已截断（NOT_COMMITTED）”与“命运未决（UNKNOWN）”。
 */
public class RaftRetryException extends RuntimeException {
	private final boolean definitelyNotCommitted;

	public RaftRetryException() {
		this.definitelyNotCommitted = false;
	}

	public RaftRetryException(String msg) {
		super(msg);
		this.definitelyNotCommitted = false;
	}

	public RaftRetryException(String msg, Throwable cause) {
		super(msg, cause);
		this.definitelyNotCommitted = false;
	}

	private RaftRetryException(String msg, boolean definitelyNotCommitted) {
		super(msg);
		this.definitelyNotCommitted = definitelyNotCommitted;
	}

	/** 构造明确未提交（日志未写入或已确认截断）的 RaftRetryException。 */
	public static RaftRetryException notCommitted(String msg) {
		return new RaftRetryException(msg, true);
	}

	/** 是否可确证对应 Raft 日志未提交（未写入日志库或已确认被截断）；false 表示命运未决（UNKNOWN）。 */
	public boolean isDefinitelyNotCommitted() {
		return definitelyNotCommitted;
	}
}

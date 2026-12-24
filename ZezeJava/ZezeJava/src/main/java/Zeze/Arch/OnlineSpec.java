package Zeze.Arch;

import java.util.Collection;
import java.util.List;

import Zeze.Builtin.ProviderDirect.BLoginKey;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.Rpc;
import Zeze.Transaction.Transaction;
import Zeze.Util.Task;

/**
 * 在线发送的统一描述：工厂收目标，setter 收选项，终结方法定时机。
 * 动词约定：无标记 = 事务感知（运行中的事务内延迟到 commit 发送，rollback 不发）；
 * Now 后缀 = 立即发送；WhileRollback = 事务回滚时发送。
 * <p>
 * 集合目标直传（工厂不预拷贝），快照语义统一由 OnlineTarget 各 record 的规范构造器负责。
 * 实例可复用、非线程安全。选项在终结方法调用时刻冻结：延迟闭包只捕获局部变量，
 * 从不捕获 spec 实例；调用后修改选项不影响已排队的发送。
 */
public class OnlineSpec {
	final Online online;
	final OnlineTarget target;
	boolean quietWhenAbsent;

	OnlineSpec(Online online, OnlineTarget target) {
		this.online = online;
		this.target = target;
	}

	// ---------------- 工厂 ----------------

	public static LoginOnlineSpec ofLogin(Online online,
												   String account, String clientId) {
		return new LoginOnlineSpec(online, account, clientId);
	}

	public static OnlineSpec ofLogins(Online online, Collection<BLoginKey> logins) {
		return new OnlineSpec(online, new OnlineTarget.Logins(logins));
	}

	public static OnlineSpec ofAccount(Online online, String account) {
		return new OnlineSpec(online, new OnlineTarget.Account(account));
	}

	public static OnlineSpec ofAccounts(Online online, Collection<String> accounts) {
		return new OnlineSpec(online, new OnlineTarget.Accounts(accounts));
	}

	public static OnlineSpec ofReliableNotify(Online online,
													   String account, String clientId,
													   String listenerName) {
		return new OnlineSpec(online, new OnlineTarget.Reliable(account, clientId, listenerName));
	}

	public static TransmitOnlineSpec ofTransmit(Online online,
														 String senderAccount, String senderClientId,
														 String actionName,
														 String targetAccount, String targetClientId) {
		return new TransmitOnlineSpec(online, senderAccount, senderClientId, actionName,
				List.of(new BLoginKey(targetAccount, targetClientId)));
	}

	public static TransmitOnlineSpec ofTransmit(Online online,
														 String senderAccount, String senderClientId,
														 String actionName,
														 Collection<BLoginKey> targets) {
		return new TransmitOnlineSpec(online, senderAccount, senderClientId, actionName, targets);
	}

	// ---------------- 选项 ----------------

	/** 目标缺席（不在线/查无此登录/未登录完成）时是否静默跳过（不记缺席日志）；默认 false 记 info/debug 日志便于排障。reliable 目标忽略此选项（底层 sendReliableNotifyDirect 不支持）。 */
	public OnlineSpec quietWhenAbsent(boolean quietWhenAbsent) {
		this.quietWhenAbsent = quietWhenAbsent;
		return this;
	}

	// ---------------- 内部 ----------------

	private void tryLog(long typeId, Protocol<?> p) {
		if (p instanceof Rpc && p.isRequest())
			throw new IllegalArgumentException(p.getClass().getName() + " is rpc. please use sendResponse");
		if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(typeId))
			AsyncSocket.log("Send", target.describe(), p);
	}

	// ---------------- 终结方法 ----------------

	/** 事务感知发送：运行中的事务内延迟到 commit 发送，否则立即发送。 */
	public void send(Protocol<?> p) {
		if (target.isEmpty())
			return; // 空目标不编码
		var typeId = p.getTypeId();
		tryLog(typeId, p);
		var t = Transaction.getCurrent();
		if (t != null && t.isRunning()) {
			// 事务内保持提交前快照编码，避免后续修改或脱离事务上下文读取受管 Bean
			send0(typeId, new Binary(p.encode()));
			return;
		}
		target.send(online, p, quietWhenAbsent);
	}

	public void send(long typeId, Binary fullEncodedProtocol) {
		if (target.isEmpty())
			return;
		send0(typeId, fullEncodedProtocol);
	}

	private void send0(long typeId, Binary data) {
		var ol = online; // 字段读进局部变量：延迟闭包只捕获局部变量，不捕获 spec 实例
		var tg = target;
		var quiet = quietWhenAbsent;
		Task.runTxnAware(() -> tg.send(ol, typeId, data, quiet));
	}

	/**
	 * 立即发送，不等事务提交（即使在事务内；之后 rollback/redo 无法撤销）。
	 *
	 * @return 发送数（空目标 0；仅供日志/统计参考，不保证等于实际送达数）
	 */
	public int sendNow(Protocol<?> p) {
		if (target.isEmpty())
			return 0; // 空目标不编码
		tryLog(p.getTypeId(), p);
		return target.send(online, p, quietWhenAbsent);
	}

	/** 同 {@link #sendNow(Protocol)}，载荷为已编码协议（typeId + 全编码字节）。 */
	public int sendNow(long typeId, Binary fullEncodedProtocol) {
		if (target.isEmpty())
			return 0;
		return target.send(online, typeId, fullEncodedProtocol, quietWhenAbsent);
	}

	/** 事务回滚时发送。 */
	public void sendWhileRollback(Protocol<?> p) {
		if (target.isEmpty())
			return;
		var typeId = p.getTypeId();
		tryLog(typeId, p);
		var data = new Binary(p.encode());
		var ol = online;
		var tg = target;
		var quiet = quietWhenAbsent;
		Transaction.whileRollback(() -> tg.send(ol, typeId, data, quiet));
	}

	public void sendWhileRollback(long typeId, Binary fullEncodedProtocol) {
		if (target.isEmpty())
			return;
		var ol = online;
		var tg = target;
		var quiet = quietWhenAbsent;
		Transaction.whileRollback(() -> tg.send(ol, typeId, fullEncodedProtocol, quiet));
	}
}

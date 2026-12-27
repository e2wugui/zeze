package Zeze.Arch;

import java.util.Collection;
import java.util.List;

import Zeze.Builtin.ProviderDirect.BLoginKey;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.Transaction;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * transmit 操作的统一描述：工厂收目标，setter 收选项，终结方法定时机。
 * transmit 是"路由动作到目标所在服务器"的另一操作族，独立于 OnlineSpec 的 send 体系。
 * 实例可复用、非线程安全；延迟闭包只捕获局部变量，从不捕获 spec 实例。
 */
public final class TransmitOnlineSpec {
	private final Online online;
	private final String senderAccount;
	private final String senderClientId;
	private final String actionName;
	private final Collection<BLoginKey> targets; // 构造时 List.copyOf 快照
	private @Nullable Serializable parameter;

	TransmitOnlineSpec(Online online, String senderAccount, String senderClientId,
					   String actionName, Collection<BLoginKey> targets) {
		this.online = online;
		this.senderAccount = senderAccount;
		this.senderClientId = senderClientId;
		this.actionName = actionName;
		this.targets = List.copyOf(targets);
	}

	public TransmitOnlineSpec parameter(@Nullable Serializable p) {
		this.parameter = p;
		return this;
	}

	private void verify() { // 每个动词开头调用：未知 actionName 立即抛。
		if (!online.getTransmitActions().containsKey(actionName))
			throw new UnsupportedOperationException("Unknown Action Name: " + actionName);
	}

	/** 事务感知：运行中的事务内延迟到 commit 执行，否则立即执行。 */
	public void transmit() {
		verify();
		var ol = online; // 字段全部读进局部变量：闭包不捕获 spec 实例
		var sa = senderAccount;
		var sc = senderClientId;
		var an = actionName;
		var tg = targets;
		var pm = parameter;
		Task.runTxnAware(() -> ol.transmit(sa, sc, an, tg, pm));
	}

	/**
	 * 立即异步调度转发任务，不等待外层事务提交。
	 * 转发任务在独立事务中处理本地目标，提交后向远端发送。
	 *
	 * <p>适用于外层事务回滚后仍需转发，且目标能处理重复请求的场景。
	 * 如果只有业务提交成功后才需要转发，使用 {@link #transmit()}。
	 *
	 * <p>外层事务 rollback 不会撤销调度，redo 可能导致本地和远程目标重复处理。
	 */
	public void transmitNow() {
		verify();
		online.transmitTask(senderAccount, senderClientId, actionName, targets, parameter).runNow();
	}

	/** 事务回滚时执行。 */
	public void transmitWhileRollback() {
		verify();
		var ol = online;
		var sa = senderAccount;
		var sc = senderClientId;
		var an = actionName;
		var tg = targets;
		var pm = parameter;
		Transaction.whileRollback(() -> ol.transmit(sa, sc, an, tg, pm));
	}
}

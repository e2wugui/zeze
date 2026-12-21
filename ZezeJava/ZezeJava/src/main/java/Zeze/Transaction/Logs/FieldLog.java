package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Transaction.Bean;
import Zeze.Transaction.Change;
import Zeze.Transaction.TransactionLog;

/**
 * 字段写入同时作为最终变更。再次写入时替换整条日志，保存点可共享原日志。
 * 引用值按原语义借用，保存点不会深拷贝引用指向的对象。
 */
public abstract class FieldLog implements TransactionLog, Change {
	private final Bean belong;
	private final int variableId;
	protected final VarHandle vh;

	protected FieldLog(Bean belong, int variableId, VarHandle vh) {
		this.belong = belong;
		this.variableId = variableId;
		this.vh = vh;
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	@Override
	public final int getVariableId() {
		return variableId;
	}
}

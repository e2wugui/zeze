package Zeze.Transaction.Collections;

import Zeze.Transaction.Bean;
import Zeze.Transaction.Savepoint;
import Zeze.Transaction.TransactionLog;
import org.jspecify.annotations.Nullable;

/** 事务内持久化集合状态基类，变更增量按需记录。 */
public abstract class CollectionTxnLog<S extends Collection> implements TransactionLog {
	protected final S source;

	protected CollectionTxnLog(S source) {
		this.source = source;
	}

	public final S getSourceBean() {
		return source;
	}

	@Override
	public final @Nullable Bean getBelong() {
		return source.parent();
	}

	@Override
	public final int getVariableId() {
		return source.variableId();
	}

	public abstract boolean hasDelta();

	@Override
	public abstract CollectionTxnLog<S> beginSavepoint();

	protected abstract void mergeFrom(CollectionTxnLog<?> child);

	@Override
	public final void endSavepoint(Savepoint parent) {
		var existing = parent.getLog(getLogKey());
		if (existing == null)
			parent.putLog(this);
		else if (existing instanceof CollectionTxnLog<?> collection)
			collection.mergeFrom(this);
		else
			throw new IllegalStateException("collection capture mode changed inside savepoint");
	}
}

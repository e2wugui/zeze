package Zeze.Transaction;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.CollectionTxnLog;
import Zeze.Util.LongHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 事务提交的变更收集器：汇总变更树与记录级变更（Put/Remove/Edit），
 * 用于通知 ChangeListener 与序列化传输。
 */
public final class Changes {
	private static final Logger logger = LogManager.getLogger(Changes.class);
	private static final AtomicLong lastIncompleteWarning = new AtomicLong();

	private @Nullable LongHashMap<BeanChange> beanChanges; // 收集日志时记录所有 Bean 修改，key 为 Bean.objectId
	private final HashMap<TableKey, Record> records = new HashMap<>(); // 收集记录级修改，用于监听通知与序列化传输
	private final IdentityHashMap<Table, Set<ChangeListener>> listeners;
	private final Savepoint finalSavepoint;

	Changes(IdentityHashMap<Table, Set<ChangeListener>> listeners, Savepoint finalSavepoint) {
		this.listeners = listeners;
		this.finalSavepoint = finalSavepoint;
	}

	/** 仅为有脏写且有监听器的表采集变更。 */
	static @Nullable Changes createIfNeeded(Transaction t) {
		IdentityHashMap<Table, Set<ChangeListener>> snapshot = null;
		for (var ar : t.getAccessedRecords().values()) {
			if (!ar.dirty)
				continue;
			var table = ar.atomicTupleRecord.record().getTable();
			var listeners = table.getChangeListenerMap().getListeners();
			if (!listeners.isEmpty()) {
				if (snapshot == null)
					snapshot = new IdentityHashMap<>();
				snapshot.putIfAbsent(table, listeners);
			}
		}
		return snapshot != null ? new Changes(snapshot, t.lastSavepoint()) : null;
	}

	LongHashMap<BeanChange> getOrCreateBeanChanges() {
		var nodes = beanChanges;
		return nodes != null ? nodes : (beanChanges = new LongHashMap<>());
	}

	/** 只创建并缓存节点，向上挂接由 collect 完成；与保存点日志迭代次序无关。 */
	@Nullable BeanChange getOrCreateBeanChange(Bean source) {
		var nodes = getOrCreateBeanChanges();
		long id = source.objectId();
		var existing = nodes.get(id);
		if (existing != null)
			return existing;
		long key = source.changeLogKey();
		var finalLog = key != 0 ? finalSavepoint.getLog(key) : null;
		// 子 Bean 的字段日志可能先于集合日志到达。两条路径都必须在创建节点前检查。
		if (finalLog instanceof CollectionTxnLog<?> collection && !collection.hasDelta()) {
			getOrCreateRecord(source).hasIncompleteDelta = true;
			return null;
		}
		var created = source.createChange(finalLog);
		nodes.put(id, created);
		return created;
	}

	private boolean isInterested(Bean source) {
		var root = source.rootInfo;
		if (root == null)
			return false;
		var record = root.record();
		assert record != null;
		return listeners.containsKey(record.getTable());
	}

	/** 事务日志可同时作为字段变更；消费筛选和变更树构建统一在这里完成。 */
	void collect(TransactionLog log) {
		if (log instanceof CollectionTxnLog<?> collection) {
			var source = collection.getSourceBean();
			if (!isInterested(source))
				return;
			var node = getOrCreateBeanChange(source);
			var parent = source.parent();
			if (node != null && parent != null)
				attach(parent, node);
		} else if (log instanceof Change change) {
			var source = log.getBelong();
			if (source != null && isInterested(source))
				attach(source, change);
		}
	}

	// 受管父链属于同一条记录，入口已按表筛选监听器。
	private void attach(Bean source, Change child) {
		while (true) {
			var node = getOrCreateBeanChange(source);
			if (node == null || !node.addChild(source, child))
				return;
			var parent = source.parent();
			if (parent == null)
				return;
			source = parent;
			child = node;
		}
	}

	private Record getOrCreateRecord(Bean source) {
		var root = source.rootInfo;
		assert root != null;
		var sourceRecord = root.record();
		assert sourceRecord != null;
		return getOrCreateRecord(root.tableKey(), sourceRecord.getTable());
	}

	private Record getOrCreateRecord(TableKey key, Table table) {
		return records.computeIfAbsent(key, k -> new Record(table));
	}

	void collectRecord(TableKey tKey, RecordAccessed ar) {
		var table = ar.atomicTupleRecord.record().getTable();
		if (!listeners.containsKey(table))
			return;

		var r = getOrCreateRecord(tKey, table);
		Bean source = ar.atomicTupleRecord.strongRef();
		if (ar.committedPutLog != null) {
			var put = ar.committedPutLog.getValue();
			r.state = put != null ? Record.Put : Record.Remove;
			r.value = put != null ? put : source;
			return;
		}
		if (r.hasIncompleteDelta) {
			records.remove(tKey);
			long last = lastIncompleteWarning.get();
			long now = System.currentTimeMillis();
			if (now - last >= 1000 && lastIncompleteWarning.compareAndSet(last, now))
				logger.warn("Skipping Edit for table {} due to incomplete collection delta. "
						+ "Register listeners before business transactions start (rate-limited 1/s)", table.getName());
			return;
		}

		// 只按当前根实例查找，旧根的修改不能进入本次 Edit。未命中时保留空编辑。
		r.state = Record.Edit;
		if (source != null && beanChanges != null) {
			r.beanChange = beanChanges.get(source.objectId());
			if (r.beanChange != null)
				r.value = source;
		}
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, records);
		return sb.toString();
	}

	void notifyListener() {
		for (var e : records.entrySet()) {
			var v = e.getValue();
			var callbacks = listeners.get(v.table);
			if (callbacks != null) {
				var k = e.getKey();
				for (var l : callbacks) {
					try {
						l.OnChanged(k.getKey(), v);
					} catch (AssertionError | Zeze.Application.LeaseHaltedError ex) {
						throw ex;
					} catch (Throwable ex) { // logger.error
						logger.error("NotifyListener exception:", ex);
					}
				}
			}
		}
	}

	void finishCollect() {
		if (beanChanges != null) beanChanges.foreachValue(BeanChange::finishCollect);
	}

	public static final class Record {
		public static final int Remove = 0;
		public static final int Put = 1;
		public static final int Edit = 2;

		private final Table table;
		// 最终 Edit 只对应当前记录值的一棵根变更；空编辑保留 null。
		private @Nullable BeanChange beanChange;
		private @Nullable Bean value;
		private int state;
		private boolean hasIncompleteDelta; // 集合增量不完整时跳过 Edit，Put 和 Remove 仍可通知。

		private Record(Table table) {
			this.table = table;
		}

		public @Nullable BeanChange getBeanChange() {
			return beanChange;
		}

		public @Nullable Change getVariableChange(int variableId) {
			return beanChange != null ? beanChange.getVariableChange(variableId) : null;
		}

		public @Nullable Bean getValue() {
			return value;
		}

		public int getState() {
			return state;
		}

		public Table getTable() {
			return table;
		}

		/** 单字节状态后，Put 写完整值，Edit 写根增量（空增量仅写结束符），Remove 无载荷。 */
		public void encode(ByteBuffer bb) {
			bb.WriteByte(state);
			switch (state) {
			case Remove:
				break;
			case Put:
				var putValue = value;
				if (putValue == null)
					throw new IllegalStateException("Put record change missing value: " + table.getName());
				putValue.encode(bb);
				break;
			case Edit:
				var root = beanChange;
				if (root != null)
					root.encode(bb);
				else
					bb.WriteByte(0);
				break;
			}
		}

		/**
		 * 将 {@link #encode(ByteBuffer)} 编码出的记录变更流式应用到接收方的非受管 Bean。
		 * Put 返回新解码的值，Remove 返回 null，Edit 原地流式复现字段和集合增量。
		 * 失败时目标 Bean 可能处于部分修改状态，调用方不应继续复用该对象。
		 */
		public static @Nullable Bean apply(Table table, @Nullable Bean previous, IByteBuffer bb) {
			Objects.requireNonNull(table, "table");
			Objects.requireNonNull(bb, "bb");
			int state = bb.ReadByte() & 0xff;
			switch (state) {
			case Remove:
				return null;
			case Put:
				var value = table.newValue();
				value.decode(bb);
				return value;
			case Edit:
				if (previous == null)
					throw new IllegalStateException("cannot apply an edit to a missing record: " + table.getName());
				if (previous.isManaged())
					throw new IllegalArgumentException("apply requires a detached bean: " + table.getName());
				previous.applyDelta(bb);
				return previous;
			default:
				throw new IllegalArgumentException("unknown record change state: " + state);
			}
		}

		@Override
		public String toString() {
			return "State=" + state + " PutValue=" + value +
				"\nChange=" + beanChange;
		}
	}

}

package Zeze.Transaction;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Set;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import Zeze.Transaction.Collections.LogCollection;
import Zeze.Util.LongHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 事务提交的变更收集器：汇总日志树与记录级变更（Put/Remove/Edit），
 * 用于通知 ChangeListener 与序列化传输。
 */
public final class Changes {
	private static final Logger logger = LogManager.getLogger(Changes.class);

	// 按需分配（无字段日志的整条 Put 不分配），getBeans 保证返回非空。
	private @Nullable LongHashMap<LogBean> beans; // 收集日志时记录所有 Bean 修改，key 为 Bean.objectId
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

	public LongHashMap<LogBean> getBeans() {
		var b = beans;
		return b != null ? b : (beans = new LongHashMap<>());
	}

	public HashMap<TableKey, Record> getRecords() {
		return records;
	}

	/** 只创建并缓存节点，向上挂接由 collect 完成；与保存点日志迭代次序无关。 */
	LogBean getOrCreateLogBean(Bean source) {
		var nodes = getBeans();
		long id = source.objectId();
		var existing = nodes.get(id);
		if (existing != null)
			return existing;
		long key = source.changeLogKey();
		var finalLog = key != 0 ? finalSavepoint.getLog(key) : null;
		var created = source.createLogBean(finalLog);
		nodes.put(id, created);
		return created;
	}

	public static final class Record {
		public static final int Remove = 0;
		public static final int Put = 1;
		public static final int Edit = 2;

		private final Table table;
		// 最终 Edit 只对应当前记录值的一棵根日志；空编辑保留 null。
		private @Nullable LogBean logBean;
		// 所有的日志修改树，key is Record.Value。不会被序列化。
		private @Nullable IdentityHashMap<Bean, LogBean> logBeans;
		private @Nullable Bean value;
		private int state;
		private boolean decoded;
		private boolean incomplete;

		public Record(Table table) {
			this.table = table;
		}

		public @Nullable LogBean getLogBean() {
			return logBean;
		}

		public @Nullable Log getVariableLog(int variableId) {
			var logBean = getLogBean();
			if (logBean != null) {
				var variables = logBean.getVariables();
				if (variables != null)
					return variables.get(variableId);
			}
			return null;
		}

		public IdentityHashMap<Bean, LogBean> getLogBeans() {
			var roots = logBeans;
			// 仍按身份保留所有旧根，最终收集时筛选当前值。
			return roots != null ? roots : (logBeans = new IdentityHashMap<>());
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

		public void collect(RecordAccessed ar) {
			decoded = false;
			logBean = null;
			value = null;
			if (ar.committedPutLog != null) { // put or remove
				var put = ar.committedPutLog.getValue();
				if (put != null) {
					value = put; // put
					state = Put;
				} else {
					value = ar.atomicTupleRecord.strongRef(); // old
					state = Remove;
				}
				return;
			}

			state = Edit;
			var roots = logBeans;
			var root = roots != null ? roots.get(ar.atomicTupleRecord.strongRef()) : null;
			if (root != null) {
				value = ar.atomicTupleRecord.strongRef(); // old
				logBean = root; // edit
			}
		}

		public void encode(ByteBuffer bb) {
			bb.WriteUInt(state);
			switch (state) {
			case Remove:
				break;
			case Put:
				//noinspection DataFlowIssue
				value.encode(bb);
				break;
			case Edit:
				var root = logBean;
				bb.WriteUInt(root != null ? 1 : 0);
				if (root != null)
					root.encode(bb);
				break;
			}
		}

		public void decode(ByteBuffer bb) {
			decoded = false;
			state = bb.ReadUInt();
			value = null;
			logBean = null;
			if (logBeans != null)
				logBeans.clear();
			switch (state) {
			case Remove:
				break;
			case Put:
				value = table.newValue();
				value.decode(bb);
				break;
			case Edit:
				int count = bb.ReadUInt();
				if (count == 1)
					logBean = LogBean.decode(0, bb);
				else if (count != 0)
					throw new IllegalArgumentException("record edit requires zero or one root log: " + count);
				break;
			default:
				throw new IllegalArgumentException("unknown record change state: " + state);
			}
			decoded = true;
		}

		/**
		 * 将已解码的记录变更应用到接收方的非受管 Bean。返回要保存的值，返回 null 表示删除。
		 * 调用方负责按记录顺序保存结果。Edit 原地应用字段和集合日志。
		 */
		public @Nullable Bean apply(@Nullable Bean previous) {
			if (!decoded)
				throw new IllegalStateException("record change must be decoded successfully before apply: " + table.getName());
			switch (state) {
			case Remove:
				return null;
			case Put:
				return value;
			case Edit:
				if (previous == null)
					throw new IllegalStateException("cannot apply an edit to a missing record: " + table.getName());
				if (previous.isManaged())
					throw new IllegalArgumentException("apply requires a detached bean: " + table.getName());
				var log = logBean;
				if (log != null)
					previous.followerApply(log);
				return previous;
			default:
				throw new IllegalStateException("unknown record change state: " + state);
			}
		}

		@Override
		public String toString() {
			var sb = new StringBuilder();
			sb.append("State=").append(state).append(" PutValue=").append(value);
			sb.append("\nLog=").append(logBean);
			sb.append("\nAllLog=");
			if (logBeans != null)
				ByteBuffer.BuildSortedString(sb, logBeans.values());
			return sb.toString();
		}
	}

	private boolean isInterested(Bean source) {
		var root = source.rootInfo;
		if (root == null)
			return false;
		var record = root.record();
		assert record != null;
		return listeners.containsKey(record.getTable());
	}

	/** 事务日志只保存提交状态；消费筛选和日志树构建统一在这里完成。 */
	void collect(TransactionLog log) {
		if (log instanceof LogCollection<?> collection) {
			var source = collection.getSourceBean();
			if (isInterested(source)) {
				if (collection.hasDelta())
					attach(source, getOrCreateLogBean(source));
				else
					getOrCreateRecord(source).incomplete = true;
			}
		} else if (log instanceof Log payload) {
			var source = log.getBelong();
			if (source != null && source.isManaged())
				collect(source, payload);
		}
	}

	void collect(Bean source, Log child) {
		if (!isInterested(source))
			return;
		var node = getOrCreateLogBean(source);
		if (node.addChild(source, child))
			attach(source, node);
	}

	private void attach(Bean source, LogBean node) {
		var parent = source.parent();
		if (parent != null) {
			collect(parent, node);
			return;
		}
		getOrCreateRecord(source).getLogBeans().put(source, node);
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

	void collectRecord(RecordAccessed ar) {
		var table = ar.atomicTupleRecord.record().getTable();
		if (!listeners.containsKey(table))
			return;

		var tKey = ar.tableKey();
		var r = getOrCreateRecord(tKey, table);
		r.collect(ar);
		if (r.state == Record.Edit && r.incomplete)
			records.remove(tKey);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, records);
		return sb.toString();
	}

	public void notifyListener() {
		for (var e : records.entrySet()) {
			var v = e.getValue();
			var callbacks = listeners.get(v.table);
			if (callbacks != null) {
				var k = e.getKey();
				for (var l : callbacks) {
					try {
						l.OnChanged(k.getKey(), v);
					} catch (Throwable ex) { // logger.error
						logger.error("NotifyListener exception:", ex);
					}
				}
			}
			// 通知后释放临时日志节点引用。
			if (v.logBeans != null)
				v.logBeans.clear();
		}
	}

	void finishCollect() {
		if (beans != null) beans.foreachValue(LogBean::finishCollect);
	}
}

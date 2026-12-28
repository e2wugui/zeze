package Zeze.Transaction;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.IdentityHashMap;
import java.util.Set;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Logs.LogInt;
import Zeze.Transaction.Logs.LogLong;
import demo.Module1.tflush;
import harness.FastServerIds;

/** Small source-collection fixture for delta encode/apply tests. */
public final class Map2TestSupport {
	@SuppressWarnings("unused")
	private static final class DummyHolder {
		int i;
		long l;
	}

	private static final VarHandle INT_VH;
	private static final VarHandle LONG_VH;

	static {
		try {
			var l = MethodHandles.lookup();
			INT_VH = l.findVarHandle(DummyHolder.class, "i", int.class);
			LONG_VH = l.findVarHandle(DummyHolder.class, "l", long.class);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	public static LogInt intLog(int id, int value) {
		return intLog(new EmptyBean(), id, value);
	}

	static LogInt intLog(Bean belong, int id, int value) {
		return new LogInt(belong, id, INT_VH, value);
	}

	public static LogLong longLog(int id, long value) {
		return new LogLong(new EmptyBean(), id, LONG_VH, value);
	}

	public static ByteBuffer encode(Change log) {
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		return bb;
	}

	public static void apply(Bean target, Change log) {
		var bb = encode(log);
		target.applyDelta(bb);
		if (!bb.isEmpty())
			throw new AssertionError("unconsumed delta bytes: " + bb.size());
	}

	private Map2TestSupport() {
	}

	public static Changes changes() {
		var current = Transaction.getCurrent();
		return new Changes(new IdentityHashMap<>(), current != null ? current.lastSavepoint() : new Savepoint());
	}

	static Changes changes(Bean interested, Savepoint savepoint) {
		var listeners = new IdentityHashMap<Table, Set<ChangeListener>>();
		var info = java.util.Objects.requireNonNull(interested.rootInfo);
		var record = java.util.Objects.requireNonNull(info.record());
		listeners.put(record.getTable(), Set.of());
		return new Changes(listeners, savepoint);
	}

	static Application newApp(String name) throws Exception {
		var id = FastServerIds.takeoverPoolNext();
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(id);
		config.setDefaultTableConf(new Config.TableConf());
		var database = new Config.DatabaseConf();
		database.setDatabaseUrl(name + '_' + id);
		config.getDatabaseConfMap().put("", database);
		var app = new Application(name + id, config);
		app.setSchemas(new demo.Schemas());
		//noinspection DataFlowIssue
		app.addTable(config.getTableConf("demo_Module1_tflush").getDatabaseName(), new tflush());
		app.start();
		return app;
	}

	public static void attach(Bean map) {
		if (!map.isManaged()) {
			var root = new EmptyBean();
			attachRoot(root);
			map.initRootInfo(root.rootInfo, root);
		}
	}

	static void attachRoot(Bean root) {
		var table = new tflush();
		var record = new Record(root) {
			@Override
			public Table getTable() {
				return table;
			}

			@Override
			public Object getObjectKey() {
				return 1L;
			}

			@Override
			public void setDirty() {
			}

			@Override
			public IGlobalAgent.AcquireResult acquire(int state, boolean fresh, boolean noWait) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void commit(RecordAccessed accessed) {
			}
		};
		var info = new Record.RootInfo(record, new TableKey(table.getId(), 1L));
		root.initRootInfo(info, null);
	}

	public static void addField(BeanChange parent, Change field) {
		parent.addChild(EmptyBean.instance, field);
	}

	public static BeanChange collect(Bean map, BeanChange childChange) {
		attach(map);
		var payload = map.createChange(null);
		payload.addChild(map, childChange);
		return payload;
	}
}

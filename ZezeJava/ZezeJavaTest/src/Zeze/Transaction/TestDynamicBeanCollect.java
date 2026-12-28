package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import org.jspecify.annotations.NullMarked;

import harness.FastServerIds;

import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Changes;
import Zeze.Transaction.ChangeListener;
import Zeze.Transaction.Change;
import Zeze.Transaction.LogDynamic;
import Zeze.Transaction.Procedure;
import java.util.IdentityHashMap;
import java.util.Set;
import Zeze.Transaction.Collections.CollOne;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Table1;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 同一事务先改内部字段再替换 Bean 时，收集顺序不能丢掉替换日志。 */
@Fast
@NullMarked
public class TestDynamicBeanCollect {
	private static final AtomicInteger NextId = new AtomicInteger(FastServerIds.TEST_DYNAMIC_BEAN_COLLECT);

	private @Nullable Table1 table1;
	private final Collector collector = new Collector();
	private @Nullable TransactionLog field;
	private @Nullable TransactionLog replacement;

	/** 捕获listener视图里dynamic14与bean12(CollOne)的变量日志。 */
	private static final class Collector implements ChangeListener {
		private @Nullable Change dynamicLog;
		private @Nullable byte[] dynamicDelta;
		private @Nullable Change bean12Log;

		void reset() {
			dynamicLog = null;
			dynamicDelta = null;
			bean12Log = null;
		}

		@Override
		public void OnChanged(Object key, Changes.Record r) {
			if (r.getState() == Changes.Record.Edit) {
				var beanChange = r.getBeanChange();
				if (beanChange != null) {
					var d = beanChange.getVariableChange(Table1.VAR_dynamic14);
					if (d != null) {
						dynamicLog = d;
						var bb = ByteBuffer.Allocate();
						d.encode(bb);
						dynamicDelta = bb.Copy();
					}
					var b = beanChange.getVariableChange(Table1.VAR_bean12);
					if (b != null)
						bean12Log = b;
				}
			}
		}
	}

	private Application startApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(NextId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("test_dynamic_collect_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf); // Memory库，独立url=独立存储
		var app = new Application("TestDynamicBeanCollect" + conf.getServerId(), conf);
		app.setSchemas(new demo.Schemas());
		// 生成的Module注册依赖完整demo.App（协议工厂等），这里直接注册本测试用到的表；
		// 表注册必须在app.start()（打开数据库）之前完成。
		app.addTable(requireNonNull(conf.getTableConf("demo_Module1_Table1")).getDatabaseName(), new Table1());
		app.start();
		table1 = (Table1)app.getTable("demo_Module1_Table1");
		Assertions.assertNotNull(table1);
		table1.getChangeListenerMap().addListener(collector);
		return app;
	}

	@Test
	public void testCollectKeepsSetBeanLog() throws Exception {
		var app = startApp();
		try {
			modifyInnerThenSetBean(app, 8_000_000L);
			assertFollowerHasSetBean(requireNonNull(collector.dynamicLog));
			checkOrder(true);
			checkOrder(false);

			// 先回放整值替换，再用下一次提交的子字段增量编辑同一实例。
			var follower = new BValue.DynamicBean_dynamic14();
			follower.applyDelta(ByteBuffer.Wrap(requireNonNull(collector.dynamicDelta)));
			var inner = Assertions.assertInstanceOf(BSimple.class, follower.getBean());
			Assertions.assertEquals(0, inner.variableId());
			Assertions.assertSame(follower, inner.parent());
			Assertions.assertEquals(999, inner.getInt_1());
			collector.reset();
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var dynamic = requireNonNull(table1).getOrAdd(8_000_000L).getDynamic14();
				Assertions.assertEquals(Table1.VAR_dynamic14, dynamic.variableId());
				var current = Assertions.assertInstanceOf(BSimple.class, dynamic.getBean());
				Assertions.assertEquals(0, current.variableId());
				current.setInt_1(1000);
				return Procedure.Success;
			}, "TestDynamicBeanCollect.EditReplacement").call());
			var delta = ByteBuffer.Wrap(requireNonNull(collector.dynamicDelta));
			follower.applyDelta(delta);
			Assertions.assertTrue(delta.isEmpty());
			Assertions.assertSame(inner, follower.getBean());
			Assertions.assertEquals(1000, inner.getInt_1());
		} finally {
			app.stop();
		}
	}

	@Test
	public void testCollectDynamicFieldLogOnly() throws Exception {
		var app = startApp();
		try {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var a = new demo.Bean1();
				a.setV1(111);
				var bv = new BValue();
				bv.setDynamic14(a);
				requireNonNull(table1).put(8_100_000L, bv);
				return Procedure.Success;
			}, "TestDynamicBeanCollect.Prepare").call());

			collector.reset();
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var v = requireNonNull(table1).getOrAdd(8_100_000L);
				((demo.Bean1)v.getDynamic14().getBean()).setV1(222); // 只改内部字段，无setBean
				v.getBean12().setInt_1(123); // 同时确认CollOne(Collection)路径不受影响
				return Procedure.Success;
			}, "TestDynamicBeanCollect.ModifyFieldOnly").call());

			// 无setBean时仍走beanChange分支（增量字段日志），typeId不变
			var bb = ByteBuffer.Allocate();
			Assertions.assertNotNull(collector.dynamicLog);
			collector.dynamicLog.encode(bb);
			var follower = new BValue.DynamicBean_dynamic14();
			follower.setBean(new demo.Bean1());
			follower.applyDelta(ByteBuffer.Wrap(bb.getBytes(0, bb.size())));
			Assertions.assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Bean1, follower.getTypeId());
			Assertions.assertEquals(222, ((demo.Bean1)follower.getBean()).getV1());
			// CollOne(Collection)分支：变量日志仍被正常收集
			Assertions.assertNotNull(collector.bean12Log, "CollOne路径的变量日志未被收集");
			var payload = ByteBuffer.Allocate();
			collector.bean12Log.encode(payload);
			var coll = new CollOne<>(new BSimple(), BSimple::new);
			coll.applyDelta(payload);
			Assertions.assertTrue(payload.isEmpty());
			Assertions.assertEquals(123, coll.getValue().getInt_1());
		} finally {
			app.stop();
		}
	}

	/** 同一事务内：先改dynamic内部bean字段，再setBean换新bean。 */
	private void modifyInnerThenSetBean(Application app, long key) {
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var a = new demo.Bean1();
			a.setV1(111);
			var bv = new BValue();
			bv.setDynamic14(a);
			requireNonNull(table1).put(key, bv);
			return Procedure.Success;
		}, "TestDynamicBeanCollect.Prepare").call());

		collector.reset();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var v = requireNonNull(table1).getOrAdd(key);
			var a = (demo.Bean1)v.getDynamic14().getBean();
			a.setV1(222); // savepoint put顺序：先字段日志(key=a.objectId+1)
			var bs = new BSimple();
			bs.setInt_1(999);
			v.setDynamic14(bs); // 后setBean日志(key=v.objectId+VAR_dynamic14)
			Assertions.assertSame(bs, v.getDynamic14().getBean());
			Assertions.assertEquals(0, bs.variableId());
			var txn = requireNonNull(Transaction.getCurrent());
			field = txn.getLog(a.objectId() + 1);
			replacement = txn.getLog(v.getDynamic14().changeLogKey());
			return Procedure.Success;
		}, "TestDynamicBeanCollect.Modify").call());
	}

	/** 编码->流式applyDelta，模拟follower/增量消费者视角。 */
	private static void assertFollowerHasSetBean(Change dynamicLog) {
		Assertions.assertNotNull(dynamicLog, "listener未收到dynamic14的修改日志");
		Assertions.assertInstanceOf(LogDynamic.class, dynamicLog);
		var bb = ByteBuffer.Allocate();
		dynamicLog.encode(bb);
		// follower端当前是旧状态（Bean1），应用日志后必须得到setBean的新状态
		var follower = new BValue.DynamicBean_dynamic14();
		follower.setBean(new demo.Bean1());
		follower.applyDelta(ByteBuffer.Wrap(bb.getBytes(0, bb.size())));
		Assertions.assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Module1_BSimple, follower.getTypeId(),
			"必须携带setBean的typeId变更（value分支），不能只编码内部bean字段日志");
		var bs = Assertions.assertInstanceOf(BSimple.class, follower.getBean());
		Assertions.assertEquals(999, bs.getInt_1());
	}

	// 复用已提交的真实日志，显式驱动两种收集顺序。独立副本防止两个顺序共享子日志。
	private void checkOrder(boolean fieldFirst) {
		var table = requireNonNull(table1);
		var listeners = new IdentityHashMap<Table, Set<ChangeListener>>();
		listeners.put(table, table.getChangeListenerMap().getListeners());
		var savepoint = new Savepoint();
		var inner = requireNonNull(field);
		var replace = requireNonNull(replacement).beginSavepoint();
		savepoint.putLog(inner);
		savepoint.putLog(replace);
		var changes = new Changes(listeners, savepoint);
		changes.collect(fieldFirst ? inner : replace);
		changes.collect(fieldFirst ? replace : inner);
		var root = requireNonNull(changes.getOrCreateBeanChanges().get(requireNonNull(replace.getBelong()).objectId()));
		assertFollowerHasSetBean(requireNonNull(root.getVariableChange(Table1.VAR_dynamic14)));
	}
}

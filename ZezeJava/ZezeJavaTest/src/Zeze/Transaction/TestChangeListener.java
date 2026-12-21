package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import harness.FastServerIds;

import Zeze.Transaction.Changes;
import Zeze.Transaction.Collections.Map1Change;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.Set1Change;
import Zeze.Transaction.Change;
import demo.Module1.BSimple;
import demo.Module2.BValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import Zeze.Net.Binary;
import Zeze.Transaction.Bean;
import Zeze.Transaction.ChangeListener;
import Zeze.Transaction.Procedure;

@NullMarked
public class TestChangeListener {
	private final demo.Module1.Table1 table = new demo.Module1.Table1();
	private @Nullable Application app;
	private @Nullable Throwable callbackError;
	private demo.Module1.@Nullable BValue follower;
	private int events;
	private int state;

	@BeforeEach
	public void testInit() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_CHANGE_LISTENER);
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("test_change_listener_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", db);
		app = new Application("TestChangeListener", conf);
		app.setSchemas(new demo.Schemas());
		app.addTable(requireNonNull(conf.getTableConf("demo_Module1_Table1")).getDatabaseName(), table);
		app.start();
		addListener();
	}

	@AfterEach
	public void testCleanup() throws Exception {
		if (app != null)
			app.stop();
	}

	private void prepare() {
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			table.remove(1L);
			return Procedure.Success;
		}, "TestChangeListener.Remove").call());

		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			value.setInt_1(123);
			value.setLong2(123);
			value.setString3("123");
			value.setBool4(true);
			value.setShort5((short)123);
			value.setFloat6(123);
			value.setDouble7(123);
			value.setBytes8(Binary.Empty);

			demo.Bean1 tempVar = new demo.Bean1();
			tempVar.setV1(1);
			value.getList9().add(tempVar);
			demo.Bean1 tempVar2 = new demo.Bean1();
			tempVar2.setV1(2);
			value.getList9().add(tempVar2);
			value.getSet10().add(123);
			value.getSet10().add(124);
			value.getMap11().put(1L, new BValue());
			value.getMap11().put(2L, new BValue());
			value.getBean12().setInt_1(123);
			value.setByte13((byte)12);
			value.setDynamic14(new BSimple());
			value.getDynamic14_demo_Module1_BSimple().setInt_1(123);
			value.getMap15().put(1L, 1L);
			value.getMap15().put(2L, 2L);
			return Procedure.Success;
		}, "TestChangeListener.Prepare").call());
	}

	@SuppressWarnings("OverwrittenKey")
	@Test
	public final void testAllType() {
		prepare();

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			value.setInt_1(124);
			value.setLong2(124);
			value.setString3("124");
			value.setBool4(false);
			value.setShort5((short)124);
			value.setFloat6(124);
			value.setDouble7(124);
			value.setBytes8(new Binary(new byte[4]));

			demo.Bean1 tempVar = new demo.Bean1();
			tempVar.setV1(1);
			value.getList9().add(tempVar);
			demo.Bean1 tempVar2 = new demo.Bean1();
			tempVar2.setV1(2);
			value.getList9().add(tempVar2);
			value.getSet10().add(124);
			value.getSet10().add(124);
			value.getMap11().put(1L, new BValue());
			value.getMap11().put(2L, new BValue());
			value.getBean12().setInt_1(124);
			value.setByte13((byte)13);
			value.setDynamic14(new BSimple());
			value.getDynamic14_demo_Module1_BSimple().setInt_1(124);
			value.getMap15().put(3L, 3L);
			value.getMap15().put(4L, 4L);

			return Procedure.Success;
		}, "TestChangeListener.Modify").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			var value = table.getOrAdd(1L);
			requireNonNull(value.getMap11().get(1L)).setS(987);
			return Procedure.Success;
		}, "TestChangeListener.EditExistingMapValue").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			value.getSet10().add(127);
			value.getSet10().remove(124);
			value.getMap11().put(5L, new BValue());
			value.getMap11().put(6L, new BValue());
			value.getMap11().remove(1L);
			value.getMap11().remove(2L);
			value.getMap15().put(5L, 5L);
			value.getMap15().put(6L, 6L);
			value.getMap15().remove(1L);
			value.getMap15().remove(2L);
			return Procedure.Success;
		}, "TestChangeListener.ModifyCollections").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			ArrayList<Integer> except = new ArrayList<>(Arrays.asList(1, 2));
			//noinspection SlowAbstractSetRemoveAll
			value.getSet10().removeAll(except);
			return Procedure.Success;
		}, "TestChangeListener.ModifySetExcept").call());
		verify(-1); // 删除不存在的元素，允许没有通知

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			ArrayList<Integer> intersect = new ArrayList<>(Arrays.asList(123, 126));
			//value.getSet10().IntersectWith(intersect);
			var set10 = value.getSet10();
			List<Integer> temp = new ArrayList<>(intersect.size());
			intersect.forEach(i -> {
				if (set10.contains(i)) {
					temp.add(i);
				}
			});
			set10.clear();
			set10.addAll(temp);
			return Procedure.Success;
		}, "TestChangeListener.ModifySetIntersect").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			ArrayList<Integer> removed = new ArrayList<>(Arrays.asList(123, 140));
			//noinspection SlowAbstractSetRemoveAll
			value.getSet10().removeAll(removed);
			return Procedure.Success;
		}, "TestChangeListener.RemoveSetMembers").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.getOrAdd(1L);
			ArrayList<Integer> Union = new ArrayList<>(Arrays.asList(123, 140));
			//value.getSet10().UnionWith(Union);
			value.getSet10().addAll(Union);
			return Procedure.Success;
		}, "TestChangeListener.ModifySetUnion").call());
		verify(Changes.Record.Edit);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			table.put(1L, new demo.Module1.BValue());
			return Procedure.Success;
		}, "TestChangeListener.PutRecord").call());
		verify(Changes.Record.Put);

		init();
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			table.remove(1L);
			return Procedure.Success;
		}, "TestChangeListener.RemoveRecord").call());
		verify(Changes.Record.Remove);
	}

	private demo.Module1.@Nullable BValue localValue;

	private void init() {
		Assertions.assertNull(callbackError);
		events = 0;
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.get(1L);
			localValue = value == null ? null : value.copy();
			return Procedure.Success;
		}, "TestChangeListener.CopyLocal").call());

		follower = localValue != null ? localValue.copy() : null;
		_CLInt1.Init(localValue);
		_ClLong2.Init(localValue);
		_CLString3.Init(localValue);
		_CLBool4.Init(localValue);
		_CLShort5.Init(localValue);
		_CLFloat6.Init(localValue);
		_CLDouble7.Init(localValue);
		_CLBytes8.Init(localValue);
		_CLList9.Init(localValue);
		_CLSet10.Init(localValue);
		_CLMap11.Init(localValue);
		_CLBean12.Init(localValue);
		_CLByte13.Init(localValue);
		_ClDynamic14.Init(localValue);
		_CLMap15.Init(localValue);
	}

	private static ByteBuffer encode(Bean snapshot) {
		snapshot.version(0);
		var bytes = ByteBuffer.Allocate();
		snapshot.encode(bytes);
		return bytes;
	}

	private void verify(int expectedState) {
		if (callbackError != null)
			throw new AssertionError("listener failed", callbackError);
		if (expectedState >= 0 || events != 0) {
			Assertions.assertEquals(1, events);
			Assertions.assertEquals(expectedState >= 0 ? expectedState : Changes.Record.Edit, state);
		}
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			demo.Module1.BValue value = table.get(1L);
			localValue = value == null ? null : value.copy();
			return Procedure.Success;
		}, "TestChangeListener.CopyLocal").call());

		if (localValue == null)
			Assertions.assertNull(follower);
		else
			Assertions.assertEquals(encode(localValue), encode(requireNonNull(follower)), "listener delta replay");
		_CLInt1.Verify(localValue);
		_ClLong2.Verify(localValue);
		_CLString3.Verify(localValue);
		_CLBool4.Verify(localValue);
		_CLShort5.Verify(localValue);
		_CLFloat6.Verify(localValue);
		_CLDouble7.Verify(localValue);
		_CLBytes8.Verify(localValue);
		_CLList9.Verify(localValue);
		_CLSet10.Verify(localValue);
		_CLMap11.Verify(localValue);
		_CLBean12.Verify(localValue);
		_CLByte13.Verify(localValue);
		_ClDynamic14.Verify(localValue);
		_CLMap15.Verify(localValue);
	}

	private void addListener() {
		var ls = new Listener();

		ls.Vars.put(demo.Module1.Table1.VAR_int_1, _CLInt1);
		ls.Vars.put(demo.Module1.Table1.VAR_long2, _ClLong2);
		ls.Vars.put(demo.Module1.Table1.VAR_string3, _CLString3);
		ls.Vars.put(demo.Module1.Table1.VAR_bool4, _CLBool4);
		ls.Vars.put(demo.Module1.Table1.VAR_short5, _CLShort5);
		ls.Vars.put(demo.Module1.Table1.VAR_float6, _CLFloat6);
		ls.Vars.put(demo.Module1.Table1.VAR_double7, _CLDouble7);
		ls.Vars.put(demo.Module1.Table1.VAR_bytes8, _CLBytes8);
		ls.Vars.put(demo.Module1.Table1.VAR_list9, _CLList9);
		ls.Vars.put(demo.Module1.Table1.VAR_set10, _CLSet10);
		ls.Vars.put(demo.Module1.Table1.VAR_map11, _CLMap11);
		ls.Vars.put(demo.Module1.Table1.VAR_bean12, _CLBean12);
		ls.Vars.put(demo.Module1.Table1.VAR_byte13, _CLByte13);
		ls.Vars.put(demo.Module1.Table1.VAR_dynamic14, _ClDynamic14);
		ls.Vars.put(demo.Module1.Table1.VAR_map15, _CLMap15);

		table.getChangeListenerMap().addListener((key, record) -> {
			try {
				Assertions.assertEquals(1L, key);
				events++;
				state = record.getState();
				switch (state) {
				case Changes.Record.Put:
					follower = ((demo.Module1.BValue)requireNonNull(record.getValue())).copy();
					break;
				case Changes.Record.Edit:
					var delta = ByteBuffer.Allocate();
					requireNonNull(record.getBeanChange()).encode(delta);
					requireNonNull(follower).applyDelta(delta);
					Assertions.assertTrue(delta.isEmpty());
					break;
				case Changes.Record.Remove:
					follower = null;
					break;
				default:
					Assertions.fail("unexpected state " + state);
				}
				ls.OnChanged(key, record);
			} catch (Throwable e) {
				callbackError = e;
			}
		});
	}

	private final CLInt1 _CLInt1 = new CLInt1();
	private final ClLong2 _ClLong2 = new ClLong2();
	private final CLString3 _CLString3 = new CLString3();
	private final CLBool4 _CLBool4 = new CLBool4();
	private final CLShort5 _CLShort5 = new CLShort5();
	private final CLFloat6 _CLFloat6 = new CLFloat6();
	private final CLDouble7 _CLDouble7 = new CLDouble7();
	private final CLBytes8 _CLBytes8 = new CLBytes8();
	private final CLList9 _CLList9 = new CLList9();
	private final CLSet10 _CLSet10 = new CLSet10();
	private final CLMap11 _CLMap11 = new CLMap11();
	private final CLBean12 _CLBean12 = new CLBean12();
	private final CLByte13 _CLByte13 = new CLByte13();
	private final ClDynamic14 _ClDynamic14 = new ClDynamic14();
	private final CLMap15 _CLMap15 = new CLMap15();

	static class Listener implements ChangeListener {
		public final HashMap<Integer, VarListener> Vars = new HashMap<>();

		@Override
		public void OnChanged(Object key, Changes.Record r) {
			switch (r.getState()) {
			case Changes.Record.Remove:
				for (var var : Vars.values())
					var.OnRemoved(key);
				break;
			case Changes.Record.Put:
				for (var var : Vars.values())
					var.OnChanged(key, requireNonNull(r.getValue()));
				break;
			case Changes.Record.Edit:
				var logbean = r.getBeanChange();
				for (var e : Vars.entrySet()) {
					//noinspection DataFlowIssue
					var vlog = logbean.getVariables().get(e.getKey());
					if (vlog != null)
						e.getValue().OnChanged(key, vlog, r);
				}
				break;
			}
		}
	}

	interface VarListener {
		void OnChanged(Object key, Bean value);

		void OnChanged(Object key, Change log, Changes.Record record);

		void OnRemoved(Object key);
	}

	@SuppressWarnings("UseBulkOperation")
	private static class CLMap15 implements VarListener {
		private @Nullable HashMap<Long, Long> newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			if (null != current) {
				newValue = new HashMap<>();
				for (var e : current.getMap15().entrySet()) {
					newValue.put(e.getKey(), e.getValue());
				}
			} else {
				newValue = null;
			}
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			HashMap<Long, Long> newValueCopy = new HashMap<>();
			for (var e : current.getMap15().entrySet()) {
				newValueCopy.put(e.getKey(), e.getValue());
			}
			Assertions.assertEquals(requireNonNull(newValue).size(), newValueCopy.size());
			for (var e : newValue.entrySet()) {

				Long exist = newValueCopy.get(e.getKey());
				Assertions.assertTrue(newValueCopy.containsKey(e.getKey()));
				Assertions.assertEquals(e.getValue(), exist);
			}
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = new HashMap<>();
			for (var e : ((demo.Module1.BValue)value).getMap15().entrySet()) {
				newValue.put(e.getKey(), e.getValue());
			}
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			@SuppressWarnings("unchecked")
			var noteMap1 = (Map1Change<Long, Long>)note;

			for (var a : noteMap1.getModified().entrySet()) {
				if (a.getValue() != null)
					requireNonNull(newValue).put(a.getKey(), a.getValue());
				else
					requireNonNull(newValue).remove(a.getKey());
			}
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class ClDynamic14 implements VarListener {
		private @Nullable Bean newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = current == null ? null : current.getDynamic14().copy();
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			Assertions.assertEquals(requireNonNull(newValue).typeId(), current.getDynamic14().typeId());
			if (newValue.typeId() == BSimple.TYPEID) {
				BSimple newSimple = newValue instanceof BSimple ? (BSimple)newValue : null;
				Zeze.Transaction.Bean tempVar = current.getDynamic14().getBean();
				BSimple currentSimple = tempVar instanceof BSimple ? (BSimple)tempVar : null;
				Assertions.assertNotNull(newSimple);
				Assertions.assertNotNull(currentSimple);
				Assertions.assertEquals(newSimple.getInt_1(), currentSimple.getInt_1());
			}
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getDynamic14();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getDynamic14();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class CLByte13 implements VarListener {
		private byte newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getByte13() : (byte)255;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(((byte)255), newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getByte13());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getByte13();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getByte13();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = (byte)255;
		}
	}

	private static class CLBean12 implements VarListener {
		private @Nullable BSimple newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			if (null != current) {
				newValue = current.getBean12().copy();
			} else {
				newValue = null;
			}
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			Assertions.assertEquals(requireNonNull(newValue).getInt_1(), current.getBean12().getInt_1());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getBean12().copy();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getBean12().copy();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	@SuppressWarnings("UseBulkOperation")
	private static class CLMap11 implements VarListener {
		private @Nullable HashMap<Long, BValue> newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			if (null != current) {
				newValue = new HashMap<>();
				for (var e : current.getMap11().entrySet()) {
					newValue.put(e.getKey(), e.getValue().copy());
				}
			} else {
				newValue = null;
			}
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			HashMap<Long, BValue> newValueCopy = new HashMap<>();
			for (var e : current.getMap11().entrySet()) {
				newValueCopy.put(e.getKey(), e.getValue().copy());
			}
			Assertions.assertEquals(requireNonNull(newValue).size(), newValueCopy.size());
			for (var e : newValue.entrySet()) {
				BValue exist = newValueCopy.get(e.getKey());
				Assertions.assertTrue(newValueCopy.containsKey(e.getKey()));
				Assertions.assertEquals(e.getValue().getS(), exist.getS());
			}
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = new HashMap<>();
			for (var e : ((demo.Module1.BValue)value).getMap11().entrySet()) {
				newValue.put(e.getKey(), e.getValue().copy());
			}
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			@SuppressWarnings("unchecked")
			var noteMap2 = (Map2Change<Long, BValue>)note;
			noteMap2.forEachUpsert((changedKey, changedValue) -> requireNonNull(newValue).put(changedKey, changedValue));
			noteMap2.forEachRemoved(r -> requireNonNull(newValue).remove(r));
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	@SuppressWarnings("UseBulkOperation")
	private static class CLSet10 implements VarListener {
		private @Nullable HashSet<Integer> newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			if (null != current) {
				newValue = new HashSet<>();
				for (var i : current.getSet10()) {
					newValue.add(i);
				}
			} else {
				newValue = null;
			}
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			HashSet<Integer> newValueCopy = new HashSet<>();
			for (var i : current.getSet10()) {
				newValueCopy.add(i);
			}
			Assertions.assertEquals(requireNonNull(newValue).size(), newValueCopy.size());
			for (var i : newValue) {
				Assertions.assertTrue(newValueCopy.contains(i));
			}
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = new HashSet<>();
			for (var i : ((demo.Module1.BValue)value).getSet10()) {
				newValue.add(i);
			}
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			@SuppressWarnings("unchecked")
			var noteSet = (Set1Change<Integer>)note;
			for (var a : noteSet.getModified().entrySet()) {
				if (a.getValue() != null)
					requireNonNull(newValue).add(a.getKey());
				else
					requireNonNull(newValue).remove(a.getKey());
			}
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class CLList9 implements VarListener {
		private @Nullable ArrayList<demo.Bean1> newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			if (null != current) {
				newValue = new ArrayList<>();
				for (var e : current.getList9()) {
					newValue.add(e.copy());
				}
			} else {
				newValue = null;
			}
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			Assertions.assertEquals(requireNonNull(newValue).size(), current.getList9().size());
			for (int i = 0; i < newValue.size(); ++i) {
				Assertions.assertEquals(newValue.get(i).getV1(), current.getList9().get(i).getV1());
			}
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = new ArrayList<>();
			for (var e : ((demo.Module1.BValue)value).getList9()) {
				newValue.add(e.copy());
			}
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = new ArrayList<>();
			for (var e : requireNonNull(((demo.Module1.BValue)record.getValue())).getList9()) {
				newValue.add(e.copy());
			}
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class CLBytes8 implements VarListener {
		private @Nullable Binary newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = current == null ? null : current.getBytes8();
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getBytes8());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getBytes8();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getBytes8();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class CLDouble7 implements VarListener {
		private double newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getDouble7() : 0;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(0, newValue, 0.0001);
				return;
			}
			Assertions.assertEquals(newValue, current.getDouble7(), 0.0001);
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getDouble7();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getDouble7();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = 0;
		}
	}

	private static class CLFloat6 implements VarListener {
		private float newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getFloat6() : 0;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(0, newValue, 0.001);
				return;
			}
			Assertions.assertEquals(newValue, current.getFloat6(), 0.001);
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getFloat6();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getFloat6();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = 0;
		}
	}

	private static class CLShort5 implements VarListener {
		private short newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getShort5() : (short)-1;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(-1, newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getShort5());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getShort5();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getShort5();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = -1;
		}
	}

	private static class CLBool4 implements VarListener {
		private boolean newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) && current.isBool4();
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertFalse(newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.isBool4());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).isBool4();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).isBool4();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = false;
		}

	}

	private static class CLString3 implements VarListener {
		private @Nullable String newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = current == null ? null : current.getString3();
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertNull(newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getString3());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getString3();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getString3();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = null;
		}
	}

	private static class ClLong2 implements VarListener {
		private long newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getLong2() : -1;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(-1, newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getLong2());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getLong2();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getLong2();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = -1;
		}
	}

	private static class CLInt1 implements VarListener {
		private int newValue;

		public final void Init(demo.Module1.@Nullable BValue current) {
			newValue = (null != current) ? current.getInt_1() : -1;
		}

		public final void Verify(demo.Module1.@Nullable BValue current) {
			if (null == current) {
				Assertions.assertEquals(-1, newValue);
				return;
			}
			Assertions.assertEquals(newValue, current.getInt_1());
		}

		@Override
		public final void OnChanged(Object key, Bean value) {
			newValue = ((demo.Module1.BValue)value).getInt_1();
		}

		@Override
		public final void OnChanged(Object key, Change note, Changes.Record record) {
			newValue = requireNonNull(((demo.Module1.BValue)record.getValue())).getInt_1();
		}

		@Override
		public final void OnRemoved(Object key) {
			newValue = -1;
		}
	}
}

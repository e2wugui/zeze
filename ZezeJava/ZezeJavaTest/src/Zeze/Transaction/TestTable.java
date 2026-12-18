package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Util.FuncLong;
import demo.Module1.BValue;
import demo.Module1.Key;
import demo.Module1.Table1;
import demo.Module1.Table2;
import harness.FastServerIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class TestTable {
	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_TABLE);
	private final Table1 first = new Table1();
	private final Table2 second = new Table2();
	private Application app;

	@BeforeEach
	void start() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setTakeoverMode("off");
		config.setServerId(nextId.getAndIncrement());
		config.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl("table_crud_" + config.getServerId());
		config.getDatabaseConfMap().put("", db);
		app = new Application("TestTable", config);
		app.setSchemas(new demo.Schemas());
		app.addTable("", first);
		app.addTable("", second);
		app.start();
	}

	@AfterEach
	void stop() throws Exception {
		if (app != null)
			app.stop();
	}

	private void commit(String name, FuncLong action) {
		Assertions.assertEquals(Procedure.Success, app.newProcedure(action, name).call(), name);
	}

	private static void fill(BValue v) {
		v.setInt_1(1);
		v.setLong2(2);
		v.setString3("3");
		v.setBool4(true);
		v.setShort5((short)5);
		v.setFloat6(6);
		v.setDouble7(7);
		v.getList9().add(new demo.Bean1());
		v.getSet10().add(10);
		v.getMap11().put(1L, new demo.Module2.BValue());
		v.getBean12().setInt_1(12);
		v.setByte13((byte)13);

	}

	private static void check(BValue v) {
		Assertions.assertEquals(1, v.getInt_1());
		Assertions.assertEquals(2, v.getLong2());
		Assertions.assertEquals("3", v.getString3());
		Assertions.assertTrue(v.isBool4());
		Assertions.assertEquals(5, v.getShort5());
		Assertions.assertEquals(6, v.getFloat6(), 0.001);
		Assertions.assertEquals(7, v.getDouble7(), 0.001);
		Assertions.assertEquals(1, v.getList9().size());
		Assertions.assertTrue(v.getSet10().contains(10));
		Assertions.assertEquals(1, v.getSet10().size());
		Assertions.assertEquals(1, v.getMap11().size());
		Assertions.assertEquals(12, v.getBean12().getInt_1());
		Assertions.assertEquals(13, v.getByte13());
		Assertions.assertTrue(v.getMap11().containsKey(1L));
	}

	private void create() {
		commit("create", () -> {
			Assertions.assertNull(first.get(1L));
			fill(first.getOrAdd(1L));
			return Procedure.Success;
		});
	}

	@Test
	void updatePreservesEarlierCollectionEntries() {
		create();
		commit("update", () -> {
			var v = requireNonNull(first.get(1L));
			v.setInt_1(11);
			v.setLong2(22);
			v.setString3("33");
			v.setBool4(true);
			v.setShort5((short)55);
			v.setFloat6(66);
			v.setDouble7(77);
			v.getList9().add(new demo.Bean1());
			v.getSet10().add(1010);
			v.getMap11().put(2L, new demo.Module2.BValue());
			v.getBean12().setInt_1(1212);
			v.setByte13((byte)131);
			return Procedure.Success;
		});
		commit("read updated row", () -> {
			var v = requireNonNull(first.get(1L));
			Assertions.assertEquals(11, v.getInt_1());
			Assertions.assertEquals(22, v.getLong2());
			Assertions.assertEquals("33", v.getString3());
			Assertions.assertTrue(v.isBool4());
			Assertions.assertEquals(55, v.getShort5());
			Assertions.assertEquals(66, v.getFloat6(), 0.001);
			Assertions.assertEquals(77, v.getDouble7(), 0.001);
			Assertions.assertEquals(2, v.getList9().size());
			Assertions.assertTrue(v.getSet10().contains(10));
			Assertions.assertTrue(v.getSet10().contains(1010));
			Assertions.assertEquals(2, v.getSet10().size());
			Assertions.assertEquals(2, v.getMap11().size());
			Assertions.assertEquals(1212, v.getBean12().getInt_1());
			Assertions.assertEquals((byte)131, v.getByte13());
			Assertions.assertTrue(v.getMap11().containsKey(1L));
			Assertions.assertTrue(v.getMap11().containsKey(2L));
			first.remove(1L);
			return Procedure.Success;
		});
	}

	@Test
	void testGetOrAdd() {
		create();
		commit("read and remove", () -> {
			check(requireNonNull(first.get(1L)));
			first.remove(1L);
			Assertions.assertNull(first.get(1L));
			return Procedure.Success;
		});
		commit("verify deletion", () -> {
			Assertions.assertNull(first.get(1L));
			return Procedure.Success;
		});
	}

	@ParameterizedTest(name = "include composite key table = {0}")
	@ValueSource(booleans = {false, true})
	void putAndRemoveAcrossTransactions(boolean both) {
		var key = new Key((short)1, "");
		commit("put", () -> {
			Assertions.assertNull(first.get(1L));
			var row = new BValue();
			fill(row);
			first.put(1L, row);
			Assertions.assertEquals(row, first.get(1L));
			if (both) {
				Assertions.assertNull(second.get(key));
				var other = new BValue();
				fill(other);
				second.put(key, other);
				Assertions.assertTrue(other.isManaged());
				Assertions.assertEquals(other, second.get(key));
			}
			return Procedure.Success;
		});
		commit("read and remove", () -> {
			check(requireNonNull(first.get(1L)));
			first.remove(1L);
			Assertions.assertNull(first.get(1L));
			if (both) {
				check(requireNonNull(second.get(key)));
				second.remove(key);
				Assertions.assertNull(second.get(key));
			}
			return Procedure.Success;
		});
	}
}

package Zeze.Transaction;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Arch.Online;
import Zeze.Builtin.Online.BAny;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import dynamicred.Demo.Amount;
import dynamicred.Demo.Line;
import dynamicred.Demo.Order;
import dynamicred.Demo.Quantity;
import harness.Fast;
import harness.FastServerIds;
import harness.proc.Procs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestDynamicListIncrementalApply {
	@Test
	public void restoresNestedChangeThroughHandwrittenRegistration(@TempDir Path dir) throws Exception {
		runProbe(dir, HandwrittenHost.class);
	}

	public static final class HandwrittenHost extends EmptyBean {
		public static final class OrderDynamic extends DynamicBean {
			public OrderDynamic() {
				super(1);
			}

			private OrderDynamic(Bean value) {
				super(1, value);
			}

			@Override
			public long toTypeId(Bean bean) {
				return 1;
			}

			@Override
			public Bean toBean(long typeId) {
				return new Order();
			}

			@Override
			protected OrderDynamic createCopy(Bean value) {
				return new OrderDynamic(value);
			}
		}

		public static void main(String[] args) {
			var source = new OrderDynamic();
			var order = new Order();
			source.setBean(order);
			var inner = new LogDynamic(order, 7, order.getDirectQuantity());
			inner.setValue(new Quantity(52));
			var edit = new LogBean(0, order);
			edit.addChild(order, inner);
			var outer = new LogDynamic(new HandwrittenHost(), 1, source);
			outer.addChild(source, edit);
			var input = ByteBuffer.Allocate();
			outer.encode(input);
			var target = new OrderDynamic();
			var copy = new Order();
			target.setBean(copy);
			target.applyDelta(input);
			assertTrue(input.isEmpty());
			assertEquals(52, assertInstanceOf(Quantity.class, copy.getDirectQuantity().getBean()).getQuantity());
		}
	}

	@Test
	public void restoresNestedAndGTableChanges(@TempDir Path dir) throws Exception {
		runProbe(dir, Probe.class);
	}

	@Test
	public void restoresRuntimeTypeInSeparateProcess(@TempDir Path dir) throws Exception {
		runProbe(dir, RuntimeTypeProbe.class, "write");
		runProbe(dir, RuntimeTypeProbe.class, "replay");
	}

	private void runProbe(Path dir, Class<?> probe, String... probeArgs) throws Exception {
		// 运行时类型注册仍是进程全局状态，写入和重放分别启动。
		var classpath = new LinkedHashSet<String>();
		for (var loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
			if (loader instanceof URLClassLoader urls) {
				for (var url : urls.getURLs()) {
					if (url.getProtocol().equals("file"))
						classpath.add(Path.of(url.toURI()).toAbsolutePath().toString());
				}
			}
		}
		for (var entry : System.getProperty("java.class.path").split(File.pathSeparator))
			classpath.add(Path.of(entry).toAbsolutePath().toString());

		var args = new ArrayList<>(List.of("-ea", "-cp", String.join(File.pathSeparator, classpath), probe.getName(),
				Integer.toString(FastServerIds.takeoverPoolNext())));
		args.addAll(List.of(probeArgs));
		var argsFile = dir.resolve("java.args");
		Files.write(argsFile, args.stream().map(arg -> '"' + arg.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList(),
				Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var output = dir.resolve(probeArgs.length == 0 ? "probe.log" : probeArgs[0] + ".log");
		var child = new ProcessBuilder(Procs.JAVAW, "@" + argsFile)
				.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
		try {
			assertTrue(child.waitFor(45, TimeUnit.SECONDS), () -> "Incremental apply timed out: " + output);
			assertEquals(0, child.exitValue(), Files.readString(output));
		} finally {
			if (child.isAlive())
				assertTrue(child.destroyForcibly().waitFor(5, TimeUnit.SECONDS), () -> "Still running: " + output);
		}
	}

	private static Application newApp(String serverId) throws Exception {
		var conf = new Config();
		conf.setServerId(Integer.parseInt(serverId));
		conf.setServiceManager("disable");
		conf.setTakeoverMode("off");
		conf.setCheckpointMode(CheckpointMode.Immediately);
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("dynamic_list_incremental_replay_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", db);
		return new Application("DynamicListIncrementalApply", conf);
	}

	public static final class RuntimeTypeProbe {
		private static final Path changesFile = Path.of("changes.bin");

		public static void main(String[] args) throws Exception {
			var writing = args[1].equals("write");
			var app = newApp(args[0]);
			try {
				Online.register(Order.class);
				app.start();
				var table = new TableDynamic<Long, BAny>(app, "runtime_dynamic_incremental", key -> {
					var bb = ByteBuffer.Allocate();
					bb.WriteLong(key);
					return bb;
				}, ByteBuffer::ReadLong, BAny::new, false, null, Long.class, BAny.class);
				if (writing)
					writeChanges(app, table);
				else
					applyChanges(table);
			} finally {
				app.stop();
			}
		}

		private static void writeChanges(Application app, TableDynamic<Long, BAny> table) throws Exception {
			var records = capture(table);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var row = new BAny();
				row.getAny().setBean(new Order());
				table.put(1L, row);
				return Procedure.Success;
			}, "InsertOrder").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var row = Objects.requireNonNull(table.get(1L));
				var order = assertInstanceOf(Order.class, row.getAny().getBean());
				order.getDirectQuantity().setBean(new Quantity(52));
				return Procedure.Success;
			}, "ReplaceDirectQuantity").call());

			Files.write(changesFile, records.Copy());
		}

		private static void applyChanges(TableDynamic<Long, BAny> table) throws Exception {
			var rows = apply(table, BAny.class, ByteBuffer.Wrap(Files.readAllBytes(changesFile)), 2);
			var order = assertInstanceOf(Order.class, Objects.requireNonNull(rows.get(1L)).getAny().getBean());
			assertEquals(52, assertInstanceOf(Quantity.class, order.getDirectQuantity().getBean()).getQuantity());
		}
	}

	private static <V extends Bean> ByteBuffer capture(TableDynamic<Long, V> table) {
		var records = ByteBuffer.Allocate();
		table.getChangeListenerMap().addListener((key, record) -> {
			var payload = ByteBuffer.Allocate();
			record.encode(payload);
			records.WriteLong((Long)key);
			records.WriteBytes(payload.Copy());
		});
		return records;
	}

	private static <V extends Bean> Map<Long, V> apply(TableDynamic<Long, V> table, Class<V> valueType,
			ByteBuffer records, int expected) {
		var rows = new LinkedHashMap<Long, V>();
		int count = 0;
		while (!records.isEmpty()) {
			long key = records.ReadLong();
			var payload = records.ReadByteBuffer();
			var value = table.applyChange(rows.get(key), payload);
			assertTrue(payload.isEmpty());
			if (value != null)
				rows.put(key, valueType.cast(value));
			else
				rows.remove(key);
			count++;
		}
		assertEquals(expected, count);
		return rows;
	}

	public static final class Probe {
		public static final class InheritedOrder extends Order {
		}

		private static <T extends DynamicBean> T value(T wrapper, Bean bean) {
			wrapper.setBean(bean);
			return wrapper;
		}

		private static void changeNestedValues(Application app, TableDynamic<Long, Order> orders) {
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var order = Objects.requireNonNull(orders.get(1001L));
				order.getLines().add(value(new Order.DynamicBean_Lines(), new Line()));
				order.getLines().add(value(new Order.DynamicBean_Lines(), new Line()));
				order.getAmountGrid().put(1, 1, value(new Order.DynamicBean_AmountGrid(), new Amount(30)));
				order.getQuantityGridSource().put(1, 1, value(new Order.DynamicBean_QuantityGridSource(), new Quantity(40)));
				var sameFieldGrid = new Order().getQuantityGrid();
				sameFieldGrid.put(1, 1, value(new Order.DynamicBean_QuantityGrid(), new Quantity(40)));
				order.getQuantityGrid().assign(sameFieldGrid);
				return Procedure.Success;
			}, "InsertLinesAndGridRows").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var order = Objects.requireNonNull(orders.get(1001L));
				order.getLines().remove(0);
				var line = (Line)order.getLines().get(0).getBean();
				line.getAmounts().add(value(new Line.DynamicBean_Amounts(), new Amount(21)));
				Objects.requireNonNull(order.getQuantityGrid().get(1, 1)).setBean(new Quantity(41));
				order.getQuantityGrid().put(1, 2, value(new Order.DynamicBean_QuantityGrid(), new Quantity(42)));
				order.getDirectAmount().setBean(new Amount(51));
				order.getDirectQuantity().setBean(new Quantity(52));
				order.getQuantityMap().put(1, value(new Order.DynamicBean_QuantityMap(), new Quantity(61)));
				order.getAmountSorted().put(1, value(new Order.DynamicBean_AmountSorted(), new Amount(62)));
				return Procedure.Success;
			}, "ChangeNestedValues").call());
		}

		private static void assertQuantity(Order order) {
			assertTrue(order.getAmounts().isEmpty());
			assertEquals(1, order.getQuantities().size());
			var item = order.getQuantities().get(0);
			assertEquals(7, item.getTypeId());
			var quantity = assertInstanceOf(Quantity.class, item.getBean(), "Order.Quantities[0]");
			assertEquals(42, quantity.getQuantity());
		}

		private static void assertNestedValues(Order order) {
			assertEquals(1, order.getLines().size());
			var line = assertInstanceOf(Line.class, order.getLines().get(0).getBean());
			assertEquals(21, assertInstanceOf(Amount.class, line.getAmounts().get(0).getBean()).getAmount());
			assertEquals(30, assertInstanceOf(Amount.class, Objects.requireNonNull(order.getAmountGrid().get(1, 1)).getBean()).getAmount());
			assertEquals(41, assertInstanceOf(Quantity.class, Objects.requireNonNull(order.getQuantityGrid().get(1, 1)).getBean()).getQuantity());
			assertEquals(42, assertInstanceOf(Quantity.class, Objects.requireNonNull(order.getQuantityGrid().get(1, 2)).getBean()).getQuantity());
			var source = Objects.requireNonNull(order.getQuantityGridSource().get(1, 1));
			assertEquals(40, assertInstanceOf(Quantity.class, source.getBean()).getQuantity());
			assertEquals(51, assertInstanceOf(Amount.class, order.getDirectAmount().getBean()).getAmount());
			assertEquals(52, assertInstanceOf(Quantity.class, order.getDirectQuantity().getBean()).getQuantity());
			assertEquals(61, assertInstanceOf(Quantity.class, Objects.requireNonNull(order.getQuantityMap().get(1)).getBean()).getQuantity());
			assertEquals(62, assertInstanceOf(Amount.class, Objects.requireNonNull(order.getAmountSorted().get(1)).getBean()).getAmount());
		}

		public static void main(String[] args) throws Exception {
			var app = newApp(args[0]);
			try {
				app.start();
				var orders = new TableDynamic<Long, Order>(app, "dynamic_list_incremental_orders", key -> {
					var bb = ByteBuffer.Allocate();
					bb.WriteLong(key);
					return bb;
				}, ByteBuffer::ReadLong, InheritedOrder::new, false, null, Long.class, InheritedOrder.class);
				var records = capture(orders);
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					orders.put(1001L, new InheritedOrder());
					return Procedure.Success;
				}, "InsertOrder").call());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var order = Objects.requireNonNull(orders.get(1001L));
					var quantity = new Quantity();
					quantity.setQuantity(42);
					var item = new Order.DynamicBean_Quantities();
					item.setBean(quantity);
					order.getQuantities().add(item);
					return Procedure.Success;
				}, "AppendQuantity").call());

				// 先在构造嵌套值之前回放两条变更，再从头回放完整四条，避免提前初始化掩盖缺陷。
				assertQuantity(Objects.requireNonNull(apply(orders, Order.class,
						ByteBuffer.Wrap(records.Copy()), 2).get(1001L)));
				changeNestedValues(app, orders);
				var order = Objects.requireNonNull(apply(orders, Order.class, records, 4).get(1001L));
				assertQuantity(order);
				assertNestedValues(order);
			} finally {
				app.stop();
			}
		}
	}
}

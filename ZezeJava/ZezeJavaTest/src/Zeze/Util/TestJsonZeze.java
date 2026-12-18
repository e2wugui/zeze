package Zeze.Util;

import org.jspecify.annotations.Nullable;
import harness.Fast;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Objects;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Vector3;
import Zeze.Serialize.Vector3Int;
import Zeze.Transaction.Data;
import Zeze.Transaction.DynamicData;
import Zeze.Util.FloatList;
import Zeze.Util.IntHashMap;
import Zeze.Util.IntHashSet;
import Zeze.Util.IntList;
import Zeze.Util.JsonReader;
import Zeze.Util.JsonWriter;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.LongHashMap;
import Zeze.Util.LongHashSet;
import Zeze.Util.LongList;
import Zeze.Util.LongMap;
import Zeze.Util.Vector3IntList;
import Zeze.Util.Vector3List;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import dynamicred.Demo.Amount;
import dynamicred.Demo.Order;

@Fast
public class TestJsonZeze {
	private static final String PAYLOAD = "{int_1:456,extra:[{s:'},]'},2]}";

	private static String[] dynamicOrders(String field, long typeId, String payload) {
		String id = "typeId:" + typeId;
		String value = field + ":" + payload;
		return new String[]{"{" + id + "," + value + "}", "{" + value + ",/* type */" + id + "}"};
	}

	@Test
	public void dynamicFieldsInEitherOrder() {
		for (String text : dynamicOrders("bean", BSimple.TYPEID, PAYLOAD)) {
			var bean = Json.parse(text, BValue.DynamicBean_map26.class);
			assertNotNull(bean);
			assertEquals(BSimple.TYPEID, bean.getTypeId());
			assertEquals(456, assertInstanceOf(BSimple.class, bean.getBean()).getInt_1());
		}
		for (String text : dynamicOrders("data", BSimple.TYPEID, PAYLOAD)) {
			var data = Json.parse(text, BValue.Data.DynamicData_map26.class);
			assertNotNull(data);
			assertEquals(BSimple.TYPEID, data.getTypeId());
			assertEquals(456, assertInstanceOf(BSimple.Data.class, data.getData()).getInt_1());
		}
	}

	@Test
	public void dynamicWritesTypeIdFirst() {
		var bean = new BValue.DynamicBean_map26();
		bean.setBean(new BSimple());
		String prefix = "{\"typeId\":" + BSimple.TYPEID + ",";
		assertTrue(Json.toCompactString(bean).startsWith(prefix + "\"bean\":"));
		assertTrue(Json.toCompactString(bean.toData()).startsWith(prefix + "\"data\":"));
	}

	@Test
	public void dynamicRespectsNestingLimit() {
		for (String text : dynamicOrders("bean", BSimple.TYPEID, PAYLOAD)) {
			assertThrows(IllegalStateException.class,
					() -> new JsonReader().setMaxDepth(1).buf(text).parse(BValue.DynamicBean_map26.class));
		}
	}

	@Test
	public void dynamicDeferredPayloadRestoresReaderPosition() throws ReflectiveOperationException {
		var list = new JsonReader().buf("[{bean:" + PAYLOAD + ",typeId:" + BSimple.TYPEID + "},{typeId:0,bean:{}}]")
				.parseArray(null, BValue.DynamicBean_map26.class);
		assertNotNull(list);
		assertEquals(2, list.size());
		var iter = list.iterator();
		assertEquals(456, assertInstanceOf(BSimple.class, Objects.requireNonNull(iter.next()).getBean()).getInt_1());
		assertTrue(Objects.requireNonNull(iter.next()).isEmpty());
	}

	@Test
	public void dynamicUnknownIdPreservesExistingValue() {
		var bean = new BValue.DynamicBean_map26();
		bean.setBean(new BSimple());
		var data = bean.toData();
		var oldBean = bean.getBean();
		var oldData = data.getData();
		for (String text : dynamicOrders("bean", 999, "{}")) {
			assertThrows(IllegalStateException.class, () -> Json.parse(text, bean));
			assertSame(oldBean, bean.getBean());
			assertEquals(BSimple.TYPEID, bean.getTypeId());
		}
		for (String text : dynamicOrders("data", 999, "{}")) {
			assertThrows(IllegalStateException.class, () -> Json.parse(text, data));
			assertSame(oldData, data.getData());
			assertEquals(BSimple.TYPEID, data.getTypeId());
		}
	}

	@Test
	public void dynamicMissingOrZeroIdResetsValue() {
		var bean = new BValue.DynamicBean_map26();
		bean.setBean(new BSimple());
		var data = bean.toData();
		Json.parse("{}", bean);
		assertTrue(bean.isEmpty());
		bean.setBean(new BSimple());
		Json.parse("{bean:" + PAYLOAD + "}", bean);
		assertTrue(bean.isEmpty());
		Json.parse("{typeId:0}", data);
		assertTrue(data.isEmpty());
	}

	@Test
	public void dynamicMissingOrNullPayloadKeepsFactoryDefault() {
		var bean = new BValue.DynamicBean_map26();
		Json.parse("{typeId:" + BSimple.TYPEID + "}", bean);
		assertInstanceOf(BSimple.class, bean.getBean());
		for (String text : dynamicOrders("bean", BSimple.TYPEID, "null")) {
			var old = bean.getBean();
			Json.parse(text, bean);
			assertNotSame(old, bean.getBean());
			assertEquals(0, assertInstanceOf(BSimple.class, bean.getBean()).getInt_1());
		}
	}

	@Test
	public void dynamicNonObjectPreservesExistingValue() {
		var bean = new BValue.DynamicBean_map26();
		var old = new BSimple();
		bean.setBean(old);
		for (String text : new String[]{"[]", "42", "'text'"}) {
			assertSame(bean, Json.parse(text, bean));
			assertSame(old, bean.getBean());
		}
	}

	@Test
	public void dynamicDuplicatesDoNotRollBackEarlierFields() {
		var bean = new BValue.DynamicBean_map26();
		bean.setBean(new BSimple());
		var data = bean.toData();
		var old = data.getData();
		assertThrows(IllegalArgumentException.class, () -> Json.parse("{typeId:0,typeId:0}", bean));
		assertTrue(bean.isEmpty());
		assertThrows(IllegalArgumentException.class, () -> Json.parse("{data:{},data:{},typeId:0}", data));
		assertSame(old, data.getData());
		assertThrows(IllegalArgumentException.class,
				() -> Json.parse("{typeId:" + BSimple.TYPEID + ",data:" + PAYLOAD + ",data:{}}", data));
		assertEquals(456, assertInstanceOf(BSimple.Data.class, data.getData()).getInt_1());
	}

	private static final class ExtendedData extends DynamicData {
		long revision;
		final BValue.Data.DynamicData_map26 nested = new BValue.Data.DynamicData_map26();

		@Override
		public long toTypeId(Data value) {
			return value.typeId();
		}

		@Override
		public @Nullable Data toData(long id) {
			return id == BSimple.TYPEID ? new BSimple.Data() : null;
		}
	}

	@Test
	public void dynamicSubclassFieldsAndNestedPayloadsAreIndependent() {
		String id = "typeId:" + BSimple.TYPEID;
		var value = Json.parse("{data:" + PAYLOAD + ",nested:{data:{int_1:7}," + id + "},revision:9," + id + "}",
				ExtendedData.class);
		assertNotNull(value);
		assertEquals(9, value.revision);
		assertEquals(7, assertInstanceOf(BSimple.Data.class, value.nested.getData()).getInt_1());
		assertEquals(456, assertInstanceOf(BSimple.Data.class, value.getData()).getInt_1());
	}

	@Test
	public void dynamicFilteredFieldsStayAbsent() throws ReflectiveOperationException {
		var json = new Json();
		var bean = new BValue.DynamicBean_map26();
		bean.setBean(new BSimple());
		String text = "{bean:" + PAYLOAD + ",typeId:" + BSimple.TYPEID + "}";
		json.fieldNameFilter = (type, field) -> field.getName().equals("typeId") ? null : field.getName();
		new JsonReader().buf(text).parse(json, bean);
		assertTrue(bean.isEmpty());
		json.clearClassMetas();
		json.fieldNameFilter = (type, field) -> field.getName().equals("bean") ? null : field.getName();
		new JsonReader().buf("{bean:{_int_1:7},typeId:" + BSimple.TYPEID + "}").parse(json, bean);
		assertEquals(0, assertInstanceOf(BSimple.class, bean.getBean()).getInt_1());
	}

	@Test
	public void dynamicDataParserCanKeepOrClearPayload() throws ReflectiveOperationException {
		var json = new Json();
		var meta = json.getClassMeta(BSimple.Data.class);
		var data = new BValue.Data.DynamicData_map26();
		for (String text : dynamicOrders("data", BSimple.TYPEID, "{}")) {
			meta.setParser((reader, cm, field, obj, parent) -> {
				assertSame(data, parent);
				assertNotNull(field);
				assertEquals("data", field.getName());
				assertSame(data.getData(), obj);
				assertNotNull(obj);
				obj.setInt_1(7);
				return reader.parse0(obj, cm);
			});
			new JsonReader().buf(text).parse(json, data);
			assertEquals(7, assertInstanceOf(BSimple.Data.class, data.getData()).getInt_1());
			meta.setParser((reader, cm, field, obj, parent) -> null);
			new JsonReader().buf(text).parse(json, data);
			assertTrue(data.isEmpty());
		}
	}

	@Test
	public void dynamicFieldFilterAndPayloadParser() throws ReflectiveOperationException {
		var json = new Json();
		json.fieldNameFilter = (type, field) -> switch (field.getName()) {
			case "typeId" -> "kind";
			case "bean" -> "body";
			default -> field.getName();
		};
		int[] calls = {0};
		json.getClassMeta(BSimple.class).setParser((reader, meta, field, obj, parent) -> {
			calls[0]++;
			return reader.parse0(new BSimple(), meta);
		});
		String id = "kind:" + BSimple.TYPEID;
		for (String text : new String[]{"{" + id + ",body:{_int_1:1}}", "{body:{_int_1:1}," + id + "}"}) {
			var bean = new JsonReader().buf(text).parse(json, BValue.DynamicBean_map26.class);
			assertNotNull(bean);
			assertEquals(1, assertInstanceOf(BSimple.class, bean.getBean()).getInt_1());
		}
		assertEquals(2, calls[0]);
	}

	@Test
	public void dynamicParsersFollowJsonInstance() throws ReflectiveOperationException {
		var json = new Json();
		// 下方用默认实例写入，两个实例需采用相同的字段命名规则。
		json.fieldNameFilter = Json.instance.fieldNameFilter;
		var dataClass = BValue.Data.DynamicData_map26.class;
		var beanClass = BValue.DynamicBean_map26.class;
		var dataMeta = json.getClassMeta(dataClass);
		assertNotNull(dataMeta.getParser());
		assertNotNull(json.getClassMeta(beanClass).getParser());

		var value = new BSimple.Data();
		value.setInt_1(456);
		var data = new BValue.Data.DynamicData_map26();
		data.setData(value);
		var text = Json.toCompactString(data);
		var parsed = new JsonReader().buf(text).parse(json, dataClass);
		assertNotNull(parsed);
		assertEquals(456, assertInstanceOf(BSimple.Data.class, parsed.getData()).getInt_1());

		var bean = new JsonReader().buf(Json.toCompactString(data.toBean())).parse(json, beanClass);
		assertNotNull(bean);
		assertEquals(456, assertInstanceOf(BSimple.class, bean.getBean()).getInt_1());

		dataMeta.setParser((reader, meta, field, obj, parent) -> data);
		assertSame(data, new JsonReader().buf("{}").parse(json, dataClass));
		json.clearClassMetas();
		var restored = new JsonReader().buf(text).parse(json, dataClass);
		assertNotNull(restored);
		assertNotSame(data, restored);
		assertEquals(456, assertInstanceOf(BSimple.Data.class, restored.getData()).getInt_1());
	}

	@Test
	public void testDynamicBean() throws ReflectiveOperationException {
		BValue v = new BValue();
		BValue.DynamicBean_map26 db = new BValue.DynamicBean_map26();
		BSimple s = new BSimple();
		s.setInt_1(456);
		db.setBean(s);
		v.getMap26().put(new Key((short)123, ""), db);
		String j = new JsonWriter().setPrettyFormat(true).setWriteNull(true).setDepthLimit(9).write(v).toString();
		BValue v2 = new JsonReader().buf(j).parse(new BValue());
		assertNotNull(v2);
		assertEquals(1, v2.getMap26().size());
		Map.Entry<Key, BValue.DynamicBean_map26> e = v2.getMap26().iterator().next();
		assertEquals(Key.class, e.getKey().getClass());
		assertEquals(123, e.getKey().getS());
		assertEquals(BSimple.TYPEID, e.getValue().typeId());
		assertEquals(BSimple.class, e.getValue().getBean().getClass());
		assertEquals(456, ((BSimple)e.getValue().getBean()).getInt_1());

		String standaloneJson = Json.toCompactString(db);
		BValue.DynamicBean_map26 standaloneParsed = Json.parse(standaloneJson, BValue.DynamicBean_map26.class);
		assertNotNull(standaloneParsed);
		assertEquals(BSimple.TYPEID, standaloneParsed.getTypeId());
		assertEquals(456, assertInstanceOf(BSimple.class, standaloneParsed.getBean()).getInt_1());

	}

	@Test
	public void sortedDynamicAmountsRoundTrip() throws ReflectiveOperationException {
		Order order = new Order();
		Order.DynamicBean_AmountSorted sortedElem = new Order.DynamicBean_AmountSorted();
		sortedElem.setBean(new Amount(88));
		order.getAmountSorted().put(3, sortedElem);
		String orderJson = Json.toCompactString(order);
		Order parsedOrder = Json.parse(orderJson, new Order());
		assertNotNull(parsedOrder);
		assertEquals(1, parsedOrder.getAmountSorted().size());
		Order.DynamicBean_AmountSorted parsedSorted = parsedOrder.getAmountSorted().get(3);
		assertNotNull(parsedSorted);
		assertEquals(88, assertInstanceOf(Amount.class, parsedSorted.getBean()).getAmount());

	}

	@Test
	public void dynamicDataMapRoundTrips() throws ReflectiveOperationException {
		BValue.Data d = new BValue.Data();
		BValue.Data.DynamicData_map26 dd = new BValue.Data.DynamicData_map26();
		BSimple.Data sd = new BSimple.Data();
		sd.setInt_1(456);
		dd.setData(sd);
		d.getMap26().put(new Key((short)123, ""), dd);
		String j = new JsonWriter().setPrettyFormat(true).setWriteNull(true).setDepthLimit(9).write(d).toString();
		BValue.Data v2 = new JsonReader().buf(j).parse(new BValue.Data());
		assertNotNull(v2);
		assertEquals(1, v2.getMap26().size());
		Map.Entry<Key, BValue.Data.DynamicData_map26> e = v2.getMap26().entrySet().iterator().next();
		assertEquals(Key.class, e.getKey().getClass());
		assertEquals(123, e.getKey().getS());
		assertEquals(BSimple.Data.TYPEID, e.getValue().typeId());
		assertEquals(BSimple.Data.class, e.getValue().getData().getClass());
		assertEquals(456, ((BSimple.Data)e.getValue().getData()).getInt_1());
	}

	// byte[], Binary, ByteBuffer
	@Test
	public void testBytes() throws ReflectiveOperationException {
		class B {
			byte @Nullable [] b1;
			@Nullable Binary b2;
			@Nullable ByteBuffer b3;
			byte[] b11 = ByteBuffer.Empty;
			Binary b22 = Binary.Empty;
			ByteBuffer b33 = ByteBuffer.Wrap(ByteBuffer.Empty);

			void check(@Nullable B actual) {
				assertNotNull(actual);
				assertArrayEquals(b1, actual.b1, "b1");
				assertEquals(b2, actual.b2, "b2");
				assertEquals(b3, actual.b3, "b3");
				assertArrayEquals(b11, actual.b11, "b11");
				assertEquals(b22, actual.b22, "b22");
				assertEquals(b33, actual.b33, "b33");
			}
		}

		B b = new B();
		var s = new JsonWriter().setFlags(0).write(b).toString();
		B bb = new JsonReader().buf(s).parse(B.class);
		b.check(bb);

		b.b1 = new byte[0];
		b.b2 = new Binary(new byte[0]);
		b.b3 = ByteBuffer.Allocate();
		b.b11 = new byte[]{'0', 0, -1, 0x7f, (byte)0x80};
		b.b22 = new Binary(new byte[]{'A', 'B', 'C'}, 1, 1);
		b.b33 = ByteBuffer.Wrap(new byte[]{'a', 'b', 'c'}, 1, 1);
		var d = new JsonWriter().setFlags(0).write(b).toBytes();
		bb = new JsonReader().buf(d).parse(B.class);
		b.check(bb);
	}

	// IntList, LongList, FloatList, Vector3List, Vector3IntList
	@Test
	public void testList() throws ReflectiveOperationException {
		class L {
			@Nullable IntList il;
			@Nullable LongList ll;
			@Nullable FloatList fl;
			@Nullable Vector3List v3l;
			@Nullable Vector3IntList v3il;

			void check(@Nullable L actual) {
				assertNotNull(actual);
				assertEquals(il, actual.il, "il");
				assertEquals(ll, actual.ll, "ll");
				assertEquals(fl, actual.fl, "fl");
				assertEquals(v3l, actual.v3l, "v3l");
				assertEquals(v3il, actual.v3il, "v3il");
			}
		}

		L l = new L();
		var s = new JsonWriter().setFlags(0).write(l).toString();
		L ll = new JsonReader().buf(s).parse(L.class);
		l.check(ll);

		l.il = new IntList();
		l.ll = new LongList();
		l.fl = new FloatList();
		l.v3l = new Vector3List();
		l.v3il = new Vector3IntList();
		s = new JsonWriter().setFlags(0).write(l).toString();
		ll = new JsonReader().buf(s).parse(L.class);
		l.check(ll);

		l.il.add(Integer.MIN_VALUE);
		l.ll.add(Long.MIN_VALUE);
		l.ll.add(Long.MAX_VALUE);
		l.fl.add(-Float.MAX_VALUE);
		l.fl.add(Float.MIN_VALUE);
		l.fl.add(Float.MAX_VALUE);
		l.v3l.add(new Vector3(1.1f, 2.2f, 3.3f));
		l.v3l.add(new Vector3(-4.4f, -5.5f, -6.6f));
		l.v3il.add(new Vector3Int(1, 2, 3));
		s = new JsonWriter().setFlags(0).write(l).toString();
		ll = new JsonReader().buf(s).parse(L.class);
		l.check(ll);
	}

	// IntHashSet, LongHashSet
	@Test
	public void testSet() throws ReflectiveOperationException {
		class S {
			@Nullable IntHashSet is;
			@Nullable LongHashSet ls;

			void check(@Nullable S actual) {
				assertNotNull(actual);
				assertEquals(is, actual.is, "is");
				assertEquals(ls, actual.ls, "ls");
			}
		}

		S s = new S();
		var t = new JsonWriter().setFlags(0).write(s).toString();
		S ss = new JsonReader().buf(t).parse(S.class);
		s.check(ss);

		s.is = new IntHashSet();
		s.ls = new LongHashSet();
		t = new JsonWriter().setFlags(0).write(s).toString();
		ss = new JsonReader().buf(t).parse(S.class);
		s.check(ss);

		s.is.add(Integer.MIN_VALUE);
		s.ls.add(Long.MIN_VALUE);
		s.ls.add(Long.MAX_VALUE);
		t = new JsonWriter().setFlags(0).write(s).toString();
		ss = new JsonReader().buf(t).parse(S.class);
		s.check(ss);
	}

	// IntHashMap, LongHashMap, LongMap
	@Test
	public void testMap() throws ReflectiveOperationException {
		class M {
			@Nullable IntHashMap<Integer> im;
			@Nullable LongHashMap<Long> lm;
			final LongMap<Integer> cm = new LongConcurrentHashMap<>();

			void check(@Nullable M actual) {
				assertNotNull(actual);
				assertEquals(im, actual.im, "im");
				assertEquals(lm, actual.lm, "lm");
				assertTrue(LongMap.equals(cm, actual.cm), "cm");
			}
		}

		M m = new M();
		var t = new JsonWriter().setFlags(0).write(m).toString();
		M mm = new JsonReader().buf(t).parse(new M());
		m.check(mm);

		m.im = new IntHashMap<>();
		m.lm = new LongHashMap<>();
		t = new JsonWriter().setFlags(0).write(m).toString();
		mm = new JsonReader().buf(t).parse(new M());
		m.check(mm);

		m.im.put(Integer.MIN_VALUE, Integer.MIN_VALUE);
		m.lm.put(Long.MIN_VALUE, Long.MIN_VALUE);
		m.lm.put(Long.MAX_VALUE, Long.MAX_VALUE);
		m.cm.put(Long.MIN_VALUE, Integer.MIN_VALUE);
		m.cm.put(Long.MAX_VALUE, Integer.MAX_VALUE);
		t = new JsonWriter().setFlags(0).write(m).toString();
		mm = new JsonReader().buf(t).parse(new M());
		m.check(mm);
	}
}

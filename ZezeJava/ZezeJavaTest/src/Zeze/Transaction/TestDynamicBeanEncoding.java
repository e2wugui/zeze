package Zeze.Transaction;

import java.util.HexFormat;
import Zeze.Builtin.Timer.BGameOnlineTimer;
import Zeze.Builtin.Timer.BSimpleTimer;
import Zeze.Builtin.Timer.BTimer;
import Zeze.Builtin.Timer.TimerObj;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Helper;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.CustomPayload;
import demo.Module1.SimpleFamily;
import demo.Module1.ValuePayload;
import dynamicred.Demo.Amount;
import dynamicred.Demo.Order;
import dynamicred.Demo.Quantity;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDynamicBeanEncoding {
	@Test
	public void sharedTimerTypeKeepsEachOwnersFieldId() {
		TimerObj scheduled = new BTimer().getTimerObj();
		TimerObj online = new BGameOnlineTimer().getTimerObj();
		scheduled.setBean(new BSimpleTimer());
		online.assign(scheduled);
		assertEquals(3, scheduled.copy().variableId());
		assertEquals(2, online.copy().variableId());
		assertEquals(BSimpleTimer.TYPEID, online.getTypeId());
		assertNotSame(scheduled.getBean(), online.getBean());
	}

	@Test
	public void readsOrderWrittenWithAnonymousDynamics() {
		// 由迁移前的 Order.encode 生成。Amount 和 Quantity 在各自的映射中都使用编号 7。
		var bytes = HexFormat.of().parseHex("1417071044d20057071044d2002507012a071042370000");
		var input = ByteBuffer.Wrap(bytes);
		var order = new Order();
		order.decode(input);
		assertTrue(input.isEmpty());
		assertEquals(1234, assertInstanceOf(Amount.class, order.getAmounts().get(0).getBean()).getAmount());
		assertEquals(1234, assertInstanceOf(Amount.class, order.getDirectAmount().getBean()).getAmount());
		assertEquals(567, assertInstanceOf(Quantity.class, order.getQuantityMap().get(42).getBean()).getQuantity());
		assertEquals(6, order.getDirectAmount().copy().variableId());
		var output = ByteBuffer.Allocate();
		order.encode(output);
		assertArrayEquals(bytes, output.Copy());
	}

	// 删除缓存字段之前由 DynamicBean.encode 和 Helper.encodeJson 输出。
	private static final String SIMPLE = "{\"int_1\":100,\"long2\":0,\"string3\":\"\",\"removed\":{\"int_1\":0}}";
	private static final String GLOBAL = "7fbea422f30c00198710406400";

	private static void check(DynamicBean field, String hex, long id, String payload) {
		var bytes = HexFormat.of().parseHex(hex);
		var json = "{\"typeId\":" + id + ",\"bean\":" + payload + "}";
		var input = ByteBuffer.Wrap(bytes);
		field.decode(input);
		assertTrue(input.isEmpty());
		assertEquals(id, field.getTypeId());
		assertEquals(json, Helper.encodeJson(field));
		field.reset();
		Helper.decodeJsonDynamic(field, json);
		var output = ByteBuffer.Allocate();
		field.encode(output);
		assertArrayEquals(bytes, output.Copy());
		assertEquals(json, Helper.encodeJson(field.copy()));
	}

	@Test
	public void readsStoredFieldsAndReproducesTheirBytes() {
		var row = new BValue();
		check(row.getDynamic14(), "0000", 0, "{}");
		check(row.getDynamic14(), "0210406400", 2, SIMPLE);
		check(row.getDynamic27(), GLOBAL, BSimple.TYPEID, SIMPLE);
		var element = row.getList43().createValue();
		row.getList43().add(element);
		check(element, GLOBAL, BSimple.TYPEID, SIMPLE);
		assertEquals("[" + Helper.encodeJson(element) + "]", Helper.encodeJson(row.getList43()));
		var data = row.toData();
		assertEquals(2, data.getDynamic14().getTypeId());
		assertEquals(BSimple.TYPEID, data.toBean().getList43().get(0).getTypeId());
		check(row.getDynamic14(), "03e701102a0000", 3, "{\"Subclass\":{\"typeId\":1,\"bean\":{\"V1\":42,\"V2\":{}}}}");
	}

	@Test
	public void validatesBeforeReplacingAndKeepsPlaceholdersPrivate() {
		var field = new ValuePayload();
		assertTrue(field.isEmpty());
		assertNotSame(EmptyBean.instance, field.getBean());
		var value = field.newBean(2);
		assertInstanceOf(BSimple.class, value);
		assertThrows(IllegalArgumentException.class, () -> field.setBean(new BValue()));
		assertThrows(IllegalStateException.class, () -> field.newBean(99));
		assertThrows(IllegalStateException.class, () -> field.decode(ByteBuffer.Wrap(new byte[]{9, 0})));
		assertSame(value, field.getBean());
		var global = new SimpleFamily();
		global.assign(field);
		assertNotSame(value, global.getBean());
		assertEquals(BSimple.TYPEID, global.typeId());
		field.setBean(null);
		assertTrue(field.isEmpty());
		var empty = field.getBean();
		field.reset();
		assertNotSame(empty, field.getBean());
		assertTrue(field.isEmpty());
	}

	private static class Alias extends DynamicBean {
		Alias() {
			super(17);
		}

		private Alias(Bean value) {
			super(17, value);
		}

		@Override
		public long toTypeId(Bean value) {
			assertNotEquals(EmptyBean.class, value.getClass());
			return value instanceof BSimple ? 2 : value.typeId();
		}

		@Override
		public @Nullable Bean toBean(long id) {
			assertNotEquals(0, id);
			return id == 2 || id == 123456 ? new BSimple() : null;
		}

		@Override
		protected DynamicBean createCopy(Bean value) {
			return new Alias(value);
		}
	}

	@Test
	public void readAliasesUseCanonicalId() {
		var field = new Alias();
		var input = ByteBuffer.Allocate();
		input.WriteLong(123456);
		input.WriteByte(0);
		field.decode(input);
		assertEquals(2, field.copy().typeId());
		Helper.decodeJsonDynamic(field, "{\"bean\":{\"int_1\":100},\"typeId\":123456}");
		assertEquals(2, field.getTypeId());
		assertEquals(100, ((BSimple)field.getBean()).getInt_1());
	}

	@Test
	public void zeroBypassesBusinessMappingsAcrossAllReaders() {
		var field = new Alias();
		field.setBean(null);
		var empty = field.getBean();
		assertNotSame(empty, field.newBean(0));
		assertTrue(field.isEmpty());
		check(field, "0000", 0, "{}");
		field.newBean(2);
		var input = ByteBuffer.Wrap(new byte[]{LogDynamic.REPLACE_TAG, 0, 0, 0});
		field.applyDelta(input);
		assertTrue(input.isEmpty());
		assertTrue(field.isEmpty());
		assertEquals(0, field.getTypeId());
	}

	@Test
	public void rejectsReservedMappingsBeforeReplacement() {
		var field = new Alias() {
			@Override
			public long toTypeId(Bean value) {
				return 0;
			}

			@Override
			public Bean toBean(long id) {
				return new EmptyBean();
			}
		};
		var old = field.getBean();
		assertThrows(IllegalArgumentException.class, () -> field.setBean(new BSimple()));
		assertThrows(IllegalStateException.class, () -> field.newBean(2));
		assertSame(old, field.getBean());
	}

	@Test
	public void opaquePayloadRetainsItsOwnWireId() {
		var field = new CustomPayload();
		var input = ByteBuffer.Allocate();
		input.WriteLong(123456);
		input.WriteTag(0, 99, ByteBuffer.INTEGER);
		input.WriteLong(100);
		input.WriteByte(0);
		var bytes = input.Copy();
		field.decode(input);
		assertTrue(field.isUnknown());
		assertEquals(123456, field.getTypeId());
		assertThrows(UnknownDynamicTypeException.class, field::getBean);
		var data = field.toData().copy();
		assertTrue(data.isUnknown());
		assertThrows(UnknownDynamicTypeException.class, data::getData);
		assertArrayEquals(bytes, ByteBuffer.encode(data).Copy());
		assertArrayEquals(bytes, ByteBuffer.encode(data.toBean()).Copy());
		var output = ByteBuffer.Allocate();
		field.copy().encode(output);
		assertArrayEquals(bytes, output.Copy());
	}
}

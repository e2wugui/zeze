package Zeze.Serialize;

import java.util.HashMap;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.DynamicData;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.Json;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestDynamicDataBeanCompatibility {
	private static final class AliasData extends DynamicData {
		@Override
		protected long toTypeId(Data value) {
			assertInstanceOf(BSimple.Data.class, value);
			return 2;
		}

		@Override
		protected @Nullable Data toData(long id) {
			return id == 2 || id == 123456 ? new BSimple.Data() : null;
		}
	}

	@Test
	public void aliasesUseFieldIdForBinaryJsonCopyAndEquality() {
		var canonical = new AliasData();
		var simple = new BSimple.Data();
		simple.setInt_1(42);
		canonical.setData(simple);

		var bytes = ByteBuffer.Allocate();
		bytes.WriteLong(123456);
		simple.encode(bytes);
		var decoded = new AliasData();
		decoded.decode(bytes);
		assertTrue(bytes.isEmpty());
		assertEquals(2, decoded.typeId());
		assertEquals(canonical, decoded);
		assertEquals(canonical.hashCode(), decoded.hashCode());
		assertEquals(canonical, decoded.copy());
		var output = ByteBuffer.Allocate();
		decoded.encode(output);
		assertEquals(2, output.ReadLong());

		for (var text : new String[]{"{typeId:123456,data:{int_1:42}}", "{data:{int_1:42},typeId:123456}"}) {
			var target = new AliasData();
			Json.parse(text, target);
			assertEquals(canonical, target);
			assertTrue(Json.toCompactString(target).startsWith("{\"typeId\":2,\"data\":"));
		}
	}

	@Test
	public void generatedCopiesPreserveFieldTypesAndOwnTheirPayloads() {
		var bean = new BValue.DynamicBean_dynamic14();
		var simple = new BSimple();
		simple.setInt_1(77);
		bean.setBean(simple);
		var data = bean.toData();

		BValue.DynamicBean_dynamic14 beanCopy = bean.copy();
		BValue.Data.DynamicData_dynamic14 dataCopy = data.copy();
		assertNotEquals(bean.objectId(), beanCopy.objectId());
		assertEquals(bean.variableId(), beanCopy.variableId());
		assertEquals(bean.getTypeId(), beanCopy.getTypeId());
		assertEquals(data.getTypeId(), dataCopy.getTypeId());
		assertNotSame(bean.getBean(), beanCopy.getBean());
		assertNotSame(data.getData(), dataCopy.getData());
		assertEquals(77, assertInstanceOf(BSimple.class, beanCopy.getBean()).getInt_1());
		assertEquals(77, assertInstanceOf(BSimple.Data.class, dataCopy.getData()).getInt_1());
	}

	@Test
	public void assigningAnotherWrapperUsesTheDestinationPayloadType() {
		var source = new TestDynamicData(7);
		var payload = new ValueData();
		payload.value = 42;
		source.setData(payload);

		var target = new TestDynamicData(8);
		target.setData(source);

		assertEquals(7, source.getTypeId());
		assertEquals(8, target.getTypeId());
		assertSame(payload, target.getData());
		assertNotEquals(source, target);

		var encoded = ByteBuffer.Allocate();
		target.encode(encoded);
		var decoded = new TestDynamicData(8);
		decoded.decode(encoded);
		assertEquals(42, assertInstanceOf(ValueData.class, decoded.getData()).value);
		assertTrue(encoded.isEmpty());
	}

	@Test
	public void zeroUsesEmptyDataWithoutCallingBusinessMappings() {
		var target = new TestDynamicData(7);
		target.newData(7);
		target.setData(null);
		assertSame(EmptyBean.Data.instance, target.getData());
		assertSame(EmptyBean.Data.instance, target.newData(0));
		var bytes = ByteBuffer.Allocate();
		target.encode(bytes);
		target.newData(7);
		target.decode(bytes);
		assertTrue(bytes.isEmpty());
		assertSame(EmptyBean.Data.instance, target.getData());
		assertEquals(0, target.getTypeId());
		var invalid = new TestDynamicData(0);
		assertThrows(IllegalArgumentException.class, () -> invalid.setData(new ValueData()));
		assertTrue(invalid.isEmpty());
	}

	@Test
	public void dynamicTargetsRejectBeanTagWithoutReplacingPayload() {
		var target = new BValue.DynamicBean_dynamic14();
		var original = new BSimple();
		target.setBean(original);
		var data = target.toData();
		var originalData = data.getData();
		var input = ByteBuffer.Allocate();
		new BSimple().encode(input);

		assertThrows(IllegalStateException.class, () -> input.ReadDynamic(target, ByteBuffer.BEAN));
		assertEquals(0, input.ReadIndex);
		assertSame(original, target.getBean());
		assertThrows(IllegalStateException.class, () -> input.ReadDynamic(data, ByteBuffer.BEAN));
		assertEquals(0, input.ReadIndex);
		assertSame(originalData, data.getData());
	}

	@Test
	public void beanTargetsRejectDynamicTagBeforeReadingTypeId() {
		var dynamic = new BValue.DynamicBean_dynamic14();
		dynamic.setBean(new BSimple());
		var input = ByteBuffer.Allocate();
		dynamic.encode(input);

		assertThrows(IllegalStateException.class, () -> input.ReadBean(new BSimple(), ByteBuffer.DYNAMIC));
		assertEquals(0, input.ReadIndex);
		assertThrows(IllegalStateException.class, () -> input.ReadBean(new BSimple.Data(), ByteBuffer.DYNAMIC));
		assertEquals(0, input.ReadIndex);
	}

	@Test
	public void generatedDynamicBeanAndDynamicDataConvertBidirectionally() {
		var simple = new BSimple();
		simple.setInt_1(77);
		var dynamicBean = new BValue.DynamicBean_dynamic14();
		dynamicBean.setBean(simple);

		BValue.Data.DynamicData_dynamic14 data = dynamicBean.toData();
		assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Module1_BSimple, data.getTypeId());
		assertEquals(77, assertInstanceOf(BSimple.Data.class, data.getData()).getInt_1());

		BValue.DynamicBean_dynamic14 restored = data.toBean();
		assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Module1_BSimple, restored.getTypeId());
		assertEquals(77, assertInstanceOf(BSimple.class, restored.getBean()).getInt_1());

		var host = new BValue();
		var listElem = new BValue.DynamicBean_list43();
		listElem.setBean(simple.copy());
		host.getList43().add(listElem);
		var dataList = host.getList43().<BValue.Data.DynamicData_list43>toDataList();
		assertEquals(1, dataList.size());
		assertEquals(77, assertInstanceOf(BSimple.Data.class, dataList.get(0).getData()).getInt_1());

		var targetHost = new BValue();
		targetHost.getList43().addAllData(dataList);
		assertEquals(1, targetHost.getList43().size());
		assertEquals(77, assertInstanceOf(BSimple.class, targetHost.getList43().get(0).getBean()).getInt_1());

		var mapElem = new BValue.DynamicBean_map26();
		mapElem.setBean(simple.copy());
		var key = new Key((short)9, "k");
		host.getMap26().put(key, mapElem);
		var dataMap = new HashMap<Key, BValue.Data.DynamicData_map26>();
		host.getMap26().toDataMap(dataMap);
		targetHost.getMap26().putAllData(dataMap);
		assertEquals(77, assertInstanceOf(BSimple.class, targetHost.getMap26().get(key).getBean()).getInt_1());
	}

	private static final class TestDynamicData extends DynamicData {
		private final long payloadType;

		private TestDynamicData(long payloadType) {
			this.payloadType = payloadType;
		}

		@Override
		public long toTypeId(Data data) {
			assertInstanceOf(ValueData.class, data);
			return payloadType;
		}

		@Override
		public @Nullable Data toData(long typeId) {
			assertNotEquals(0, typeId);
			return typeId == payloadType ? new ValueData() : null;
		}
	}

	private static final class ValueData extends Data {
		private int value;

		@Override
		public void assign(Bean bean) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Bean toBean() {
			throw new UnsupportedOperationException();
		}

		@Override
		public void reset() {
			value = 0;
		}

		@Override
		public Data copy() {
			var copy = new ValueData();
			copy.value = value;
			return copy;
		}

		@Override
		public void encode(ByteBuffer output) {
			output.WriteTag(0, 1, ByteBuffer.INTEGER);
			output.WriteInt(value);
			output.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer input) {
			value = input.ReadInt(input.ReadByte());
			input.skipAllUnknownFields(input.ReadByte());
		}
	}
}

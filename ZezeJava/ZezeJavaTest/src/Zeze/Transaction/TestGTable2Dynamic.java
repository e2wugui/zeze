package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import java.util.LinkedHashMap;
import java.util.Map;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.Map2Meta;
import Zeze.Transaction.GTable.BeanMap2;
import Zeze.Transaction.GTable.GTable2;
import Zeze.Util.Json;
import dynamicred.Demo.Order;
import dynamicred.Demo.Quantity;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证手写 GTable2 的动态值工厂和 JSON 往返。 */
@Fast
public class TestGTable2Dynamic {

	private static final long TYPE_MYBEAN = 101L;
	private static final GTable2.Factory<String, Long, MDynWrapper, DynamicBeanReadOnly> FACTORY =
			GTable2.getFactory(String.class, Long.class, MDynWrapper.class);

	/** 纯字段bean（无事务逻辑，未管理环境直接读写）。 */
	public static final class MDynBean extends Bean {
		public long v;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteTag(0, 1, IByteBuffer.INTEGER);
			bb.WriteLong(v);
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			int tag = bb.ReadByte();
			if (bb.ReadTagSize(tag) == 1) {
				v = bb.ReadLong(tag);
				bb.ReadTagSize(tag = bb.ReadByte());
			} else
				v = 0;
			bb.skipAllUnknownFields(tag);
		}
	}

	public static final class MDynWrapper extends DynamicBean {
		public MDynWrapper() {
			super(1);
		}

		private MDynWrapper(Bean value) {
			super(1, value);
		}

		@Override
		public long toTypeId(Bean bean) {
			return TYPE_MYBEAN;
		}

		@Override
		public @Nullable Bean toBean(long typeId) {
			return typeId == TYPE_MYBEAN ? new MDynBean() : null;
		}

		@Override
		protected MDynWrapper createCopy(Bean value) {
			return new MDynWrapper(value);
		}
	}

	public static class HDyn {
		final GTable2<String, Long, MDynWrapper, DynamicBeanReadOnly> g = new GTable2<>(FACTORY);
	}

	// 具体 DynamicBean 子类直接走三参 getFactory，put/get 正常。
	@Test
	public void testDynamicFactoryOverload() {
		var h = new HDyn();
		var dyn = new MDynWrapper();
		var bean = new MDynBean();
		bean.v = 42;
		dyn.setBean(bean);
		h.g.put("r1", 2L, dyn);

		var v = h.g.get("r1", 2L);
		assertNotNull(v, "工厂路径put/get正常");
		assertEquals(42L, ((MDynBean)v.getBean()).v);
	}

	// 三参版对抽象基类 DynamicBean 指名拒绝。
	@Test
	public void testThreeArgFactoryNamedRejection() {
		var e = assertThrows(IllegalArgumentException.class,
				() -> GTable2.getFactory(String.class, Long.class, DynamicBean.class),
				"三参版对抽象基类DynamicBean必须指名拒绝");
		assertTrue(e.getMessage().contains("DynamicBean"),
				"报错必须指名DynamicBean，实际: " + e.getMessage());
	}

	// 动态值的 JSON 往返通过具体子类的默认构造器完成。
	@Test
	public void testDynamicValueJsonRoundTrip() {
		var h = new HDyn();
		var dyn = new MDynWrapper();
		var bean = new MDynBean();
		bean.v = 7;
		dyn.setBean(bean);
		h.g.put("r1", 2L, dyn);

		var json = Json.toCompactString(h);
		var parsed = (HDyn)Json.parse(json, new HDyn());
		var v = requireNonNull(parsed).g.get("r1", 2L);
		assertNotNull(v, "dynamic值必须经JSON往返恢复");
		assertNotNull(v.getBean(), "内部bean必须恢复");
		assertEquals(7L, ((MDynBean)v.getBean()).v);
	}

	@Test
	public void rejectsForeignRowMetaBeforeChangingTheOuterMap() {
		var order = new Order();
		var quantities = order.getQuantityGrid().getPMap2();
		var foreignMeta = Map2Meta.create(Integer.class, Order.DynamicBean_QuantityGrid.class,
				Order.DynamicBean_QuantityGrid::new);
		var foreign = new BeanMap2<Integer, Order.DynamicBean_QuantityGrid, DynamicBeanReadOnly>(foreignMeta);
		var foreignValue = new Order.DynamicBean_QuantityGrid();
		foreignValue.setBean(new Quantity(43));
		foreign.put(1, foreignValue);
		assertThrows(IllegalArgumentException.class, () -> quantities.put(1, foreign));
		assertNull(foreign.mapKey());

		var valid = quantities.createValue();
		var quantity = new Order.DynamicBean_QuantityGrid();
		quantity.setBean(new Quantity(44));
		valid.put(1, quantity);
		var batch = new LinkedHashMap<>(Map.of(2, valid));
		batch.put(3, foreign);
		assertThrows(IllegalArgumentException.class, () -> quantities.putAll(batch));
		assertTrue(quantities.isEmpty());
		assertNull(valid.mapKey());
		assertNull(foreign.mapKey());

		quantities.put(2, valid);
		var foreignRows = new Zeze.Transaction.Collections.PMap2<>(
				Map2Meta.create(Integer.class,
						(Class<BeanMap2<Integer, Order.DynamicBean_QuantityGrid, DynamicBeanReadOnly>>)(Class<?>)BeanMap2.class,
						() -> new BeanMap2<>(foreignMeta)));
		foreignRows.put(3, foreign);
		assertThrows(IllegalArgumentException.class, () -> quantities.assign(foreignRows));
		assertEquals(1, quantities.size());
		assertSame(valid, quantities.get(2));
	}
}

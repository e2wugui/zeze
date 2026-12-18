package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.Collections.List1Meta;
import Zeze.Transaction.Collections.List2Meta;
import Zeze.Transaction.Collections.Map1Meta;
import Zeze.Transaction.Collections.Map2Meta;
import Zeze.Transaction.Collections.Set1Meta;
import Zeze.Transaction.Collections.SortedMap1Meta;
import Zeze.Transaction.Collections.SortedMap2Meta;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import demo.Module1.AutoKey;
import demo.Module1.BValue;
import demo.Module1.Key;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Meta家族工厂必须拒绝非法的 Bean、DynamicBean 和抽象类型组合，并对原始/装箱类型缓存归一化。
 */
@Fast
public class TestMetaFactoryBeanRejected {

	public static class MyBean extends Bean implements Comparable<MyBean> {
		@Override
		public int compareTo(MyBean other) {
			return 0;
		}

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public abstract static class AbstractBean extends Bean {
		protected AbstractBean() {
		}

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public abstract static class AbstractSerializable implements Serializable, Comparable<AbstractSerializable> {
		public AbstractSerializable() {
		}

		@Override
		public int compareTo(AbstractSerializable other) {
			return 0;
		}

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	@Test
	public void testList1Set1RejectBeanValue() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> List1Meta.get(MyBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Set1Meta.get(MyBean.class));
	}

	@Test
	public void testMap1SortedMap1RejectBeanKeyAndValue() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map1Meta.get(MyBean.class, Long.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map1Meta.get(Long.class, MyBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap1Meta.get(MyBean.class, Long.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap1Meta.get(Long.class, MyBean.class));
	}

	@Test
	public void testMap2SortedMap2RejectBeanKey() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(MyBean.class, BValue.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.create(MyBean.class, BValue.class, BValue::new));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.get(MyBean.class, BValue.DynamicBean_map26.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(MyBean.class, BValue.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.create(MyBean.class, BValue.class, BValue::new));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.get(MyBean.class, BValue.DynamicBean_map26.class));
	}

	@Test
	public void testLegalCombinationsStillWork() {
		Assertions.assertNotNull(Map2Meta.get(Long.class, BValue.class));
		Assertions.assertNotNull(Map2Meta.create(Long.class, BValue.class, BValue::new));
		Assertions.assertNotNull(Map2Meta.get(Long.class, BValue.DynamicBean_map26.class));
		Assertions.assertNotNull(SortedMap2Meta.get(Long.class, BValue.DynamicBean_map26.class));
		Assertions.assertNotNull(List2Meta.get(BValue.DynamicBean_list43.class));
		Assertions.assertNotNull(Map1Meta.get(Long.class, Long.class));
		Assertions.assertNotNull(SortedMap1Meta.get(Long.class, Long.class));
		Assertions.assertNotNull(List2Meta.get(BValue.class));
		Assertions.assertNotNull(List1Meta.get(Long.class));
		Assertions.assertNotNull(Set1Meta.get(Long.class));
	}

	@Test
	public void testGTableBeanKeyDimensionsNotIntercepted() {
		Assertions.assertNotNull(GTable2.getFactory(Key.class, AutoKey.class, BValue.class));
		Assertions.assertNotNull(GTable1.getFactory(Key.class, AutoKey.class, Integer.class));

		var row = new Key((short)1, "r");
		var col = new AutoKey("t", 7L);
		var t2 = new GTable2<>(Key.class, AutoKey.class, BValue.class);
		var v = new BValue();
		Assertions.assertNull(t2.put(row, col, v));
		Assertions.assertSame(v, t2.get(row, col));

		var t1 = new GTable1<>(Key.class, AutoKey.class, Integer.class);
		Assertions.assertNull(t1.put(row, col, 42));
		Assertions.assertEquals(Integer.valueOf(42), t1.get(row, col));
	}

	@Test
	public void testDynamicBeanAndAbstractTypesRejectedByDefaultAndCustomMetaFactories() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> List2Meta.get(DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(Long.class, DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.create(Long.class, DynamicBean.class, BValue.DynamicBean_map26::new));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(Long.class, DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.create(Long.class, DynamicBean.class, BValue.DynamicBean_map26::new));

		Assertions.assertThrows(IllegalArgumentException.class, () -> List2Meta.get(AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(Long.class, AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(Long.class, AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> List1Meta.get(AbstractSerializable.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Set1Meta.get(AbstractSerializable.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map1Meta.get(AbstractSerializable.class, Long.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.get(AbstractSerializable.class, BValue.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap1Meta.get(AbstractSerializable.class, Long.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.get(AbstractSerializable.class, BValue.class));
		// 自定义工厂允许抽象声明基类配合具体子类构造器。
		Assertions.assertNotNull(Map2Meta.create(Long.class, AbstractBean.class, () -> new AbstractBean() {}));
	}

	@Test
	@SuppressWarnings({"rawtypes", "unchecked"})
	public void testPrimitiveAndBoxedMetaCacheShareSingleInstance() {
		Assertions.assertSame(List1Meta.get(Integer.class), List1Meta.get(int.class));
		Assertions.assertSame(Set1Meta.get(Long.class), Set1Meta.get(long.class));
		Assertions.assertSame(Map1Meta.get(Integer.class, Long.class), Map1Meta.get(int.class, long.class));
		Assertions.assertSame(Map2Meta.get(Integer.class, BValue.class), Map2Meta.get(int.class, BValue.class));
		Assertions.assertSame(SortedMap1Meta.get(Integer.class, Long.class),
				SortedMap1Meta.get((Class)int.class, long.class));
		Assertions.assertSame(SortedMap2Meta.get(Integer.class, BValue.class),
				SortedMap2Meta.get((Class)int.class, BValue.class));
	}
}

package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Collections.BeanKeyMeta;
import Zeze.Transaction.Collections.List1Meta;
import Zeze.Transaction.Collections.List2Meta;
import Zeze.Transaction.Collections.LogOneMeta;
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
 * Meta家族工厂必须拒绝Bean组合：1系容器装Bean值原位修改静默丢失、任意map族装Bean键
 * 日志簿记哈希漏命中。工厂是公开meta的唯一构建入口，在工厂层收口即封死全部绕行路径
 * （含GTable Bean行/列）。
 */
@Fast
public class TestMetaFactoryBeanRejected {

	private static final DynamicField DYNAMIC = DynamicField.declare(MyBean.class, Bean.hash64(MyBean.class.getName()),
			1, b -> 1, id -> id == 1 ? new BValue() : null);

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

	public abstract static class AbstractEncodable implements Encodable {
		@Override
		public void encode(ByteBuffer bb) {
		}
	}

	@Test
	public void testList1Set1RejectBeanValue() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> List1Meta.get(MyBean.class),
				"List1Meta.get必须拒绝Bean值（1系按值拷贝记账，原位修改静默丢失）");
		Assertions.assertThrows(IllegalArgumentException.class, () -> Set1Meta.get(MyBean.class),
				"Set1Meta.get必须拒绝Bean值");
	}

	@Test
	public void testMap1SortedMap1RejectBeanKeyAndValue() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map1Meta.get(MyBean.class, Long.class),
				"Map1Meta.get必须拒绝Bean key（日志簿记哈希漏命中）");
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map1Meta.get(Long.class, MyBean.class),
				"Map1Meta.get必须拒绝Bean值（原位修改静默丢失）");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap1Meta.get(MyBean.class, Long.class), "SortedMap1Meta.get必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap1Meta.get(Long.class, MyBean.class), "SortedMap1Meta.get必须拒绝Bean值");
	}

	@Test
	public void testMap2SortedMap2RejectBeanKey() {
		// 2系Bean值合法（受管），只拦Bean key。
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(MyBean.class, BValue.class),
				"Map2Meta.get必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.create(MyBean.class, BValue.class, BValue::new), "Map2Meta.create必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.createDynamic(MyBean.class, DYNAMIC),
				"Map2Meta.createDynamic必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.get(MyBean.class, BValue.class), "SortedMap2Meta.get必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.create(MyBean.class, BValue.class, BValue::new),
				"SortedMap2Meta.create必须拒绝Bean key");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.createDynamic(MyBean.class, DYNAMIC),
				"SortedMap2Meta.createDynamic必须拒绝Bean key");
	}

	@Test
	public void testLegalCombinationsStillWork() {
		// 合法组合零变化：2系Bean值、BeanKey专用meta、1系标量、DynamicBean工厂。
		Assertions.assertNotNull(Map2Meta.get(Long.class, BValue.class));
		Assertions.assertNotNull(Map2Meta.create(Long.class, BValue.class, BValue::new));
		Assertions.assertNotNull(Map2Meta.createDynamic(Long.class, DYNAMIC));
		Assertions.assertNotNull(Map1Meta.get(Long.class, Long.class));
		Assertions.assertNotNull(SortedMap1Meta.get(Long.class, Long.class));
		Assertions.assertNotNull(List2Meta.get(BValue.class));
		Assertions.assertNotNull(BeanKeyMeta.get(MyBean.class)); // LogBeanKey专用，不受影响
		Assertions.assertNotNull(List1Meta.get(Long.class));
		Assertions.assertNotNull(Set1Meta.get(Long.class));
	}

	@Test
	public void testGTableBeanKeyDimensionsNotIntercepted() {
		// GTable 行列均允许 BeanKey。内外两层的键校验都应拒绝普通 Bean，保留 BeanKey。
		Assertions.assertNotNull(GTable2.getFactory(Key.class, AutoKey.class, BValue.class),
				"gtable[beanKey,beanKey,bean]（生成器恒产GTable2）的meta工厂必须放行");
		Assertions.assertNotNull(GTable1.getFactory(Key.class, AutoKey.class, Integer.class),
				"gtable[beanKey,beanKey,标量]（生成器恒产GTable1）的meta工厂必须放行");

		// 构造+put/get往返：BeanKey行/列维度端到端可用（非托管，无环境依赖）。
		var row = new Key((short)1, "r");
		var col = new AutoKey("t", 7L);
		var t2 = new GTable2<>(Key.class, AutoKey.class, BValue.class);
		var v = new BValue();
		Assertions.assertNull(t2.put(row, col, v));
		Assertions.assertSame(v, t2.get(row, col), "BeanKey行/列+Bean值必须按值语义equals命中");

		var t1 = new GTable1<>(Key.class, AutoKey.class, Integer.class);
		Assertions.assertNull(t1.put(row, col, 42));
		Assertions.assertEquals(Integer.valueOf(42), t1.get(row, col), "BeanKey行/列+标量值必须命中");
	}

	@Test
	public void testDynamicBeanAndAbstractTypesRejectedByDefaultAndCustomMetaFactories() {
		Assertions.assertThrows(IllegalArgumentException.class, () -> LogOneMeta.get(DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> List2Meta.get(DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(Long.class, DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> Map2Meta.create(Long.class, DynamicBean.class, () -> new DynamicBean(DYNAMIC)));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(Long.class, DynamicBean.class));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> SortedMap2Meta.create(Long.class, DynamicBean.class, () -> new DynamicBean(DYNAMIC)));
		Assertions.assertThrows(IllegalArgumentException.class, () -> BeanKeyMeta.get(DynamicBean.class));

		Assertions.assertThrows(IllegalArgumentException.class, () -> LogOneMeta.get(AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> List2Meta.get(AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(Long.class, AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(Long.class, AbstractBean.class));
		Assertions.assertThrows(IllegalArgumentException.class, () -> BeanKeyMeta.get(AbstractEncodable.class));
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

package Zeze.Transaction.Collections;

import static java.util.Objects.requireNonNull;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.GTable.GTable2;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * assign 只存在于1系容器（PList1/PMap1/PSet1/PSortedMap1，引用共享语义），
 * 2系（PList2/PMap2/PSortedMap2）缺失同名API——用户从1系迁到2系时无对应写法。
 * 2系值为可变Bean，assign 语义为深拷贝元素赋值（复用 copy()）：
 * assign 后目标与源互不影响。
 */
@Fast
public class TestCollection2AssignDeepCopy {

	@Test
	public void testPMap2AssignDeepCopy() {
		var src = new PMap2<>(Long.class, BValue.class);
		var srcBean = new BValue();
		srcBean.setInt_1(11);
		src.put(1L, srcBean);

		var dst = new PMap2<>(Long.class, BValue.class);
		dst.assign(src);

		Assertions.assertEquals(11, requireNonNull(dst.get(1L)).getInt_1());
		Assertions.assertNotSame(srcBean, dst.get(1L), "深拷贝：不得共享元素实例");

		srcBean.setInt_1(99); // 修改源不影响目标
		Assertions.assertEquals(11, requireNonNull(dst.get(1L)).getInt_1());
		requireNonNull(dst.get(1L)).setInt_1(22); // 修改目标不影响源
		Assertions.assertEquals(99, requireNonNull(src.get(1L)).getInt_1());
	}

	@Test
	public void testPMap2AssignReplacesExisting() {
		var src = new PMap2<>(Long.class, BValue.class);
		var b = new BValue();
		b.setInt_1(1);
		src.put(1L, b);
		var dst = new PMap2<>(Long.class, BValue.class);
		dst.put(2L, new BValue()); // 目标原有条目须被清空

		dst.assign(src);

		Assertions.assertEquals(1, dst.size());
		Assertions.assertTrue(dst.containsKey(1L));
	}

	@Test
	public void testPList2AssignDeepCopy() {
		var src = new PList2<>(BValue.class);
		var srcBean = new BValue();
		srcBean.setInt_1(11);
		src.add(srcBean);

		var dst = new PList2<>(BValue.class);
		dst.assign(src);

		Assertions.assertEquals(11, dst.get(0).getInt_1());
		Assertions.assertNotSame(srcBean, dst.get(0));
		srcBean.setInt_1(99);
		Assertions.assertEquals(11, dst.get(0).getInt_1());
		dst.get(0).setInt_1(22);
		Assertions.assertEquals(99, src.get(0).getInt_1());
	}

	@Test
	public void testPSortedMap2AssignDeepCopy() {
		var src = new PSortedMap2<>(Long.class, BValue.class);
		var srcBean = new BValue();
		srcBean.setInt_1(11);
		src.put(1L, srcBean);

		var dst = new PSortedMap2<>(Long.class, BValue.class);
		dst.assign(src);

		Assertions.assertEquals(11, requireNonNull(dst.get(1L)).getInt_1());
		Assertions.assertNotSame(srcBean, dst.get(1L));
		srcBean.setInt_1(99);
		Assertions.assertEquals(11, requireNonNull(dst.get(1L)).getInt_1());
		requireNonNull(dst.get(1L)).setInt_1(22);
		Assertions.assertEquals(99, requireNonNull(src.get(1L)).getInt_1());
	}

	@Test
	public void dynamicCollectionsAssignDeepCopyAndPreserveSpecialId() {
		var sourceList = new PList2<>(SourceDynamic.class);
		var targetList = new PList2<>(SourceDynamic.class);
		var sourceValue = dynamicValue();
		sourceList.add(sourceValue);
		targetList.assign(sourceList);
		assertCopied(sourceValue, targetList.get(0));

		var sourceMap = new PMap2<>(Long.class, SourceDynamic.class);
		var targetMap = new PMap2<>(Long.class, SourceDynamic.class);
		sourceMap.put(1L, sourceValue.copy());
		targetMap.assign(sourceMap);
		assertCopied(requireNonNull(sourceMap.get(1L)), requireNonNull(targetMap.get(1L)));

		var sourceSorted = new PSortedMap2<>(Long.class, SourceDynamic.class);
		var targetSorted = new PSortedMap2<>(Long.class, SourceDynamic.class);
		sourceSorted.put(1L, sourceValue.copy());
		targetSorted.assign(sourceSorted);
		assertCopied(requireNonNull(sourceSorted.get(1L)), requireNonNull(targetSorted.get(1L)));

		var sourceGrid = new GTable2<>(Integer.class, Integer.class, SourceDynamic.class);
		var targetGrid = new GTable2<>(Integer.class, Integer.class, SourceDynamic.class);
		sourceGrid.put(1, 1, sourceValue.copy());
		targetGrid.assign(sourceGrid);
		assertCopied(requireNonNull(sourceGrid.get(1, 1)), requireNonNull(targetGrid.get(1, 1)));
	}

	@Test
	public void sameFieldCopyCanonicalizesReadAliasAndWrapperAssignRemaps() {
		var source = new PList2<>(SourceDynamic.class);
		var alias = source.createValue();
		var bytes = ByteBuffer.Allocate();
		bytes.WriteLong(10);
		new BValue().encode(bytes);
		alias.decode(bytes);
		// 旧编号 10 与 8 都解码为 BValue，编码只使用字段的规范编号 8。
		Assertions.assertEquals(8, alias.getTypeId());
		source.add(alias);
		source.add(source.createValue());

		var sameField = new PList2<>(SourceDynamic.class);
		sameField.assign(source);
		var copied = sameField.get(0);
		Assertions.assertNotSame(alias.getBean(), copied.getBean());
		Assertions.assertEquals(8, copied.getTypeId());
		var encoded = ByteBuffer.Allocate();
		copied.encode(encoded);
		Assertions.assertEquals(8, encoded.ReadLong());
		Assertions.assertInstanceOf(BValue.class, alias.toBean(8));
		Assertions.assertTrue(sameField.get(1).isEmpty());

		// 跨字段单元素赋值通过基类 DynamicBean.assign(DynamicBean) 重映射 typeId，并校验目标字段映射。
		var remapped = new TargetDynamic();
		remapped.assign(source.get(0));
		Assertions.assertEquals(7, remapped.getTypeId());

		var unsupported = new SourceDynamic();
		unsupported.setBean(new BSimple());
		Assertions.assertThrows(IllegalArgumentException.class, () -> remapped.assign(unsupported));
		Assertions.assertEquals(7, remapped.getTypeId());
	}

	public static final class SourceDynamic extends DynamicBean {
		public SourceDynamic() {
			super(1);
		}

		private SourceDynamic(Bean value) {
			super(1, value);
		}

		@Override
		public long toTypeId(Bean bean) {
			return bean instanceof BValue ? 8 : 9;
		}

		@Override
		public @Nullable Bean toBean(long typeId) {
			if (typeId == 8 || typeId == 10)
				return new BValue();
			return typeId == 9 ? new BSimple() : null;
		}

		@Override
		protected SourceDynamic createCopy(Bean value) {
			return new SourceDynamic(value);
		}

		@Override
		public SourceDynamic copy() {
			return (SourceDynamic)super.copy();
		}
	}

	public static final class TargetDynamic extends DynamicBean {
		public TargetDynamic() {
			super(2);
		}

		private TargetDynamic(Bean value) {
			super(2, value);
		}

		@Override
		public long toTypeId(Bean bean) {
			if (bean instanceof BValue)
				return 7;
			throw new IllegalArgumentException("target only accepts BValue");
		}

		@Override
		public @Nullable Bean toBean(long typeId) {
			return typeId == 7 ? new BValue() : null;
		}

		@Override
		protected TargetDynamic createCopy(Bean value) {
			return new TargetDynamic(value);
		}
	}

	private static SourceDynamic dynamicValue() {
		var value = new SourceDynamic();
		var bean = new BValue();
		bean.setInt_1(11);
		value.setBean(bean);
		return value;
	}

	private static void assertCopied(SourceDynamic source, SourceDynamic target) {
		Assertions.assertEquals(8, source.getTypeId());
		Assertions.assertEquals(8, target.getTypeId());
		Assertions.assertNotSame(source, target);
		Assertions.assertNotSame(source.getBean(), target.getBean());
		Assertions.assertEquals(11, ((BValue)target.getBean()).getInt_1());
	}

	/**
	 * 自赋值不丢内容：旧实现clear()后再copy(this)时源已空，原有元素永久丢失。
	 * 先备输入再发布（copy成功后才clear+装回）同时保证copy抛出时目标保持原值。
	 */
	@Test
	public void testSelfAssignKeepsContent() {
		var list = new PList2<>(BValue.class);
		var lb = new BValue();
		lb.setInt_1(1);
		list.add(lb);
		list.assign(list);
		Assertions.assertEquals(1, list.size(), "PList2自赋值不得清空（修复前：clear后copy已空的self）");
		Assertions.assertEquals(1, list.get(0).getInt_1());

		var map = new PMap2<>(Long.class, BValue.class);
		var mb = new BValue();
		mb.setInt_1(2);
		map.put(1L, mb);
		map.assign(map);
		Assertions.assertEquals(1, map.size(), "PMap2自赋值不得清空");
		Assertions.assertEquals(2, requireNonNull(map.get(1L)).getInt_1());

		var sorted = new PSortedMap2<>(Long.class, BValue.class);
		var sb = new BValue();
		sb.setInt_1(3);
		sorted.put(1L, sb);
		sorted.assign(sorted);
		Assertions.assertEquals(1, sorted.size(), "PSortedMap2自赋值不得清空");
		Assertions.assertEquals(3, requireNonNull(sorted.get(1L)).getInt_1());
	}
}

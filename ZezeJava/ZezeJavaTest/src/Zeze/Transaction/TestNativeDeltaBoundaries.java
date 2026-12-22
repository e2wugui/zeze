package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import java.util.HexFormat;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.LogOne;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.TestGTable2Dynamic.MDynBean;
import Zeze.Transaction.TestGTableNonBuiltinKeyJson.BDeptKey;
import Zeze.Transaction.TestLogOneDeclaredTypeMeta.BeanBase;
import Zeze.Util.Id128;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@Fast
@NullMarked
public class TestNativeDeltaBoundaries {
	private static void boundary(int type, Consumer<ByteBuffer> encode, Consumer<IByteBuffer> decode) {
		var out = ByteBuffer.Allocate();
		out.WriteTag(0, 20, type);
		encode.accept(out);
		int end = out.getWriteIndex();
		out.WriteTag(20, 21, IByteBuffer.INTEGER);
		out.WriteInt(777);
		out.WriteByte(0);
		for (boolean skip : new boolean[]{false, true}) {
			for (var in : new IByteBuffer[]{ByteBuffer.Wrap(out.Copy()), NioByteBuffer.Wrap(out.Copy())}) {
				int tag = in.ReadByte();
				assertEquals(20, in.ReadTagSize(tag));
				if (skip)
					in.SkipUnknownField(tag);
				else
					decode.accept(in);
				assertEquals(end, in.getReadIndex());
				assertEquals(0x10, in.ReadByte());
				assertEquals(777, in.ReadInt());
				assertEquals(0, in.ReadByte());
				assertTrue(in.isEmpty());
			}
		}
	}

	static void checkDelta(Change log, Consumer<IByteBuffer> apply) {
		assertEquals(IByteBuffer.BEAN, log.wireType());
		boundary(log.wireType(), log::encode, apply);
	}

	@Test
	public void handwrittenValuesKeysAndDynamicRows() {
		for (long n : new long[]{0, 1, -65, Long.MIN_VALUE, Long.MAX_VALUE}) {
			var key = new BDeptKey("部门" + n, n);
			boundary(IByteBuffer.BEAN, key::encode, in -> assertEquals(key, BDeptKey.readFrom(in)));
			var id = new Id128(n, ~n);
			boundary(IByteBuffer.BEAN, id::encode, in -> assertEquals(id, Id128.readFrom(in)));
			var value = new MDynBean();
			value.v = n;
			boundary(IByteBuffer.BEAN, value::encode, in -> {
				var copy = new MDynBean();
				copy.decode(in);
				assertEquals(n, copy.v);
			});
			var dynamic = new MDynWrapper();
			dynamic.setBean(value);
			boundary(IByteBuffer.DYNAMIC, dynamic::encode, in -> {
				var copy = new MDynWrapper();
				copy.decode(in);
				assertEquals(n, ((MDynBean)copy.getBean()).v);
			});
			var grid = new Zeze.Transaction.GTable.GTable2<Integer, BDeptKey, MDynWrapper, DynamicBeanReadOnly>(
					Zeze.Transaction.GTable.GTable2.getFactory(Integer.class, BDeptKey.class, MDynWrapper.class));
			grid.put(2, key, dynamic);
			var outer = grid.getPMap2();
			var row = requireNonNull(outer.get(2));
			boundary(IByteBuffer.BEAN, row::encode, in -> {
				var copy = outer.createValue();
				copy.decode(in);
				assertEquals(n, ((MDynBean)requireNonNull(copy.get(key)).getBean()).v);
			});
			var replace = Map2TestSupport.wireChange(outer);
			ChangeFixture.modified(replace).put(2, row);
			checkDelta(replace, in -> {
				var target = new PMap2<>(outer.getMeta());
				target.applyDelta(in);
				var newRow = requireNonNull(target.get(2));
				assertSame(target, newRow.parent());
				assertEquals(2, newRow.mapKey());
				assertEquals(n, ((MDynBean)requireNonNull(newRow.get(key)).getBean()).v);
			});
		}
	}

	@Test
	public void knownOperationsRejectUnknownFieldsAndIncorrectTypes() {
		for (byte[] bytes : new byte[][]{
				{0x14, 0x13, 0, 0}, // 删除键类型
				{0x25, 0x36, 0, 0}, // 替换键类型
				{0x25, 7, 0, 0}, // 普通 Bean 替换误标为 DYNAMIC
				{0x35, 7, 0, 0}, // changed 的值只能是 BEAN
				{0x25, 6, 0, 0x05, 6, 0, 0}, // 重复字段
				{0x44, 0, 0}, // 未知字段
		}) {
			for (var in : new IByteBuffer[]{ByteBuffer.Wrap(bytes), NioByteBuffer.Wrap(bytes)})
				assertThrows(IllegalStateException.class, () -> new PMap2<>(Integer.class, BSimple.class).applyDelta(in));
		}
		for (byte[] bytes : new byte[][]{
				{0x16, 0, 0}, {0x17, 1, 0, 0x17, 1, 0, 0}, {0x37, 1, 0, 0}, {0x17, 1, 0},
		}) {
			for (var in : new IByteBuffer[]{ByteBuffer.Wrap(bytes), NioByteBuffer.Wrap(bytes)})
				assertThrows(IllegalStateException.class, () -> new BValue.DynamicBean_dynamic14().applyDelta(in),
						HexFormat.of().formatHex(bytes));
		}
	}

	@Test
	public void oneAndDynamicReplacementEditAndEmpty() {
		var owner = new EmptyBean();
		var bean = new BeanBase();
		bean.x = Integer.MIN_VALUE;
		var one = new CollOne<>(bean, BeanBase::new);
		checkDelta(new LogOne<>(owner, 1, one, bean), in -> {
			var target = new CollOne<>(new BeanBase(), BeanBase::new);
			target.applyDelta(in);
			assertEquals(bean.x, target.getValue().x);
			assertSame(target, target.getValue().parent());
		});
		var edit = new LogOne<BeanBase>(owner, 1, one, null);
		checkDelta(edit, in -> new CollOne<>(new BeanBase(), BeanBase::new).applyDelta(in));
		var child = new BeanChange(0, bean);
		ChangeTestSupport.attach(child, bean, Map2TestSupport.intLog(1, 12));
		ChangeTestSupport.attach(edit, one, child);
		checkDelta(edit, in -> {
			var target = new CollOne<>(new BeanBase(), BeanBase::new);
			var original = target.getValue();
			target.applyDelta(in);
			assertSame(original, target.getValue());
			assertEquals(12, original.x);
		});
		var dynamic = new BValue.DynamicBean_dynamic14();
		var log = new LogDynamic(owner, 14, dynamic);
		checkDelta(log, in -> new BValue.DynamicBean_dynamic14().applyDelta(in));
		log.setValue(new demo.Bean1(7));
		checkDelta(log, in -> {
			var target = new BValue.DynamicBean_dynamic14();
			target.applyDelta(in);
			assertEquals(7, ((demo.Bean1)target.getBean()).getV1());
			assertSame(target, target.getBean().parent());
		});

		dynamic.setBean(new demo.Bean1(7));
		var change = new LogDynamic(owner, 14, dynamic);
		var editChild = new BeanChange(0, dynamic.getBean());
		ChangeTestSupport.attach(editChild, dynamic.getBean(), Map2TestSupport.intLog(1, 12));
		ChangeTestSupport.attach(change, dynamic, editChild);
		checkDelta(change, in -> {
			var target = new BValue.DynamicBean_dynamic14();
			var original = new demo.Bean1(7);
			target.setBean(original);
			target.applyDelta(in);
			assertSame(original, target.getBean());
			assertEquals(12, original.getV1());
		});
	}

	// 手写动态包装子类：供 GTable2/DynamicBean 边界测试使用。
	public static final class MDynWrapper extends DynamicBean {
		public MDynWrapper() {
			super(1);
		}

		private MDynWrapper(Bean value) {
			super(1, value);
		}

		@Override
		public long toTypeId(Bean bean) {
			return 101;
		}

		@Override
		public @Nullable Bean toBean(long typeId) {
			return new MDynBean();
		}

		@Override
		protected MDynWrapper createCopy(Bean value) {
			return new MDynWrapper(value);
		}
	}

	// 手写派生 Bean。完整值有父类分隔符，增量按唯一字段号分派。
	public static final class Bucket extends BeanBase {
		final PList2<BValue> items = new PList2<>(BValue.class);
		private @Nullable Object key;

		@SuppressWarnings("deprecation")
		public Bucket() {
			items.variableId(2);
		}

		@Override
		public void mapKey(Object key) {
			this.key = key;
		}

		@Override
		public @Nullable Object mapKey() {
			return key;
		}

		@Override
		protected void initChildrenRootInfo(Record.RootInfo root) {
			items.initRootInfo(root, this);
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteTag(0, 2, IByteBuffer.LIST);
			bb.WriteListType(items.size(), IByteBuffer.BEAN);
			for (var item : items)
				item.encode(bb);
			bb.WriteByte(1);
			super.encode(bb);
		}

		@Override
		public void decode(IByteBuffer bb) {
			items.clear();
			int field = 0;
			for (int tag; (tag = bb.ReadByte()) != 0; ) {
				if (tag == 1) {
					super.decode(bb);
					return;
				}
				field += bb.ReadTagSize(tag);
				if (field == 2 && (tag & IByteBuffer.TAG_MASK) == IByteBuffer.LIST) {
					int header = bb.ReadByte();
					for (int n = bb.ReadTagSize(header); n > 0; n--) {
						var value = new BValue();
						bb.ReadBean(value, header);
						items.add(value);
					}
				} else
					bb.SkipUnknownField(tag);
			}
		}

		@Override
		protected boolean applyDeltaField(int id, int tag, IByteBuffer in) {
			if (id != 2)
				return super.applyDeltaField(id, tag, in);
			items.applyDelta(tag, in);
			return true;
		}
	}

	@Test
	public void mapListMapEditsKeepLeafIdentity() {
		var source = new PMap2<>(Integer.class, Bucket.class);
		var bucket = source.getOrAdd(1);
		bucket.x = Integer.MAX_VALUE;
		var item = new BValue();
		bucket.items.add(item);
		var leaf = item.getMap41().getOrAdd(3L);
		leaf.setInt_1(7);
		boundary(IByteBuffer.BEAN, bucket::encode, in -> {
			var copy = new Bucket();
			copy.decode(in);
			assertEquals(bucket.x, copy.x);
			assertEquals(7, requireNonNull(copy.items.get(0).getMap41().get(3L)).getInt_1());
		});
		Map2TestSupport.attach(source);
		var changes = Map2TestSupport.changes(source, new Savepoint());
		changes.collect(leaf, Map2TestSupport.intLog(1, 7));
		checkDelta(changes.getOrCreateChange(source), in -> {
			var target = new PMap2<>(Integer.class, Bucket.class);
			var first = new BValue();
			target.getOrAdd(1).items.add(first);
			var old = new BSimple();
			first.getMap41().put(3L, old);
			target.applyDelta(in);
			assertSame(old, requireNonNull(target.get(1)).items.get(0).getMap41().get(3L));
			assertEquals(7, old.getInt_1());
		});
	}
}

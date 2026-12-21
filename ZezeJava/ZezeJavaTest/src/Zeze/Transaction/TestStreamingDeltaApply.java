package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Serialize.Vector2;
import Zeze.Transaction.Collections.BeanChange;
import Zeze.Transaction.Logs.LogInt;
import Zeze.Transaction.Logs.LogLong;
import Zeze.Transaction.Logs.LogString;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Table1;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证业务字段的前向兼容、已知操作的严格校验和记录入口。 */
@Fast
@NullMarked
public class TestStreamingDeltaApply {
	@Test
	public void unknownScalarNestedBeanAndListDeltaAreSkipped() {
		var bb = ByteBuffer.Allocate(256);
		int lastVarId = 0;

		// 已知字段 1: a
		lastVarId = bb.WriteTag(lastVarId, 1, ByteBuffer.INTEGER);
		bb.WriteInt(42);

		// 未知字段 5: FLOAT
		lastVarId = bb.WriteTag(lastVarId, 5, ByteBuffer.FLOAT);
		bb.WriteFloat(3.5f);

		// 未知字段 6: DOUBLE
		lastVarId = bb.WriteTag(lastVarId, 6, ByteBuffer.DOUBLE);
		bb.WriteDouble(9.25d);

		// 未知字段 7: VECTOR2
		lastVarId = bb.WriteTag(lastVarId, 7, ByteBuffer.VECTOR2);
		bb.WriteVector2(new Vector2(1.0f, 2.0f));

		// 未知字段 8: 嵌套 BEAN（模拟旧版客户端不认识的新 BeanKey 或嵌套值）
		lastVarId = bb.WriteTag(lastVarId, 8, ByteBuffer.BEAN);
		int nestedVarId = bb.WriteTag(0, 1, ByteBuffer.INTEGER);
		bb.WriteInt(999);
		bb.WriteTag(nestedVarId, 2, ByteBuffer.BYTES);
		bb.WriteString("nested");
		bb.WriteByte(0);

		// 未知的 ListDelta，含 ADD_RANGE 和显式下标 0。
		lastVarId = bb.WriteTag(lastVarId, 9, ByteBuffer.BEAN);
		bb.WriteTag(0, 2, ByteBuffer.LIST);
		bb.WriteListType(1, ByteBuffer.BEAN);
		bb.WriteTag(0, 1, ByteBuffer.INTEGER);
		bb.WriteInt(0);
		bb.WriteTag(1, 5, ByteBuffer.LIST);
		bb.WriteListType(2, ByteBuffer.FLOAT);
		bb.WriteFloat(0);
		bb.WriteFloat(42);
		bb.WriteByte(0);
		bb.WriteByte(0);

		bb.WriteTag(lastVarId, 30, ByteBuffer.INTEGER);
		bb.WriteLong(123456789L);
		bb.WriteByte(0);
		for (var in : new IByteBuffer[]{ByteBuffer.Wrap(bb.Copy()), NioByteBuffer.Wrap(bb.Copy())}) {
			var target = new ParentBean() {
				long sentinel;

				@Override
				protected boolean applyDeltaField(int id, int tag, IByteBuffer input) {
					if (id != 30)
						return super.applyDeltaField(id, tag, input);
					sentinel = input.ReadLong(tag);
					return true;
				}
			};
			target.b = 77L;
			target.applyDelta(in);
			assertTrue(in.isEmpty());
			assertEquals(42, target.a);
			assertEquals(77L, target.b);
			assertEquals(123456789L, target.sentinel);
		}
	}

	@Test
	public void collOneRejectsWrongTypesTruncationAndExtraOperations() {
		for (byte[] bytes : new byte[][]{
				{0x40, 1, 0}, {0x43, 1, 0, 0}, // 错误外层类型，包括旧 BYTES 帧
				{0x46}, {0x46, 0}, {0x46, 0x16, 0, 0}, // 缺少结束符
				{0x46, 0x13, 0, 0, 0}, {0x46, 0x36, 0, 0, 0},
				{0x46, 0x16, 0, 0x16, 0, 0, 0}, // 替换后又编辑
				{0x46, 0x26, 0, 0x5a, 0, 0}, // 编辑后出现未知操作
				{0x10, 1, 0x03, 0, 0}, // 业务字段号重复
		}) {
			for (var in : new IByteBuffer[]{ByteBuffer.Wrap(bytes), NioByteBuffer.Wrap(bytes)})
				assertThrows(IllegalStateException.class, () -> new BSimple().applyDelta(in),
						() -> java.util.HexFormat.of().formatHex(bytes) + " at " + in.getReadIndex());
		}
	}

	@Test
	public void dynamicEditRejectsMismatchedTargetTypeWithoutCorruptingTarget() {
		// 构造一个携带 demo.Bean1 expectedTypeId 的编辑增量
		var sourceBean = new demo.Bean1();
		var deltaPayload = ByteBuffer.Allocate(64);
		deltaPayload.WriteTag(0, 2, IByteBuffer.DYNAMIC);
		deltaPayload.WriteLong(BValue.DynamicTypeId_Dynamic14_demo_Bean1);
		var editLog = new BeanChange(0, sourceBean);
		editLog.getVariablesOrNew().put(1, new LogInt(sourceBean, 1, null, 888));
		editLog.encode(deltaPayload);
		deltaPayload.WriteByte(0);
		byte[] bytes = deltaPayload.Copy();

		// 目标当前持有 BSimple（类型分歧），应抛 IllegalStateException 且不污染 BSimple
		var followerWithOtherType = new BValue.DynamicBean_dynamic14();
		var existing = new BSimple();
		existing.setInt_1(123);
		followerWithOtherType.setBean(existing);
		assertThrows(IllegalStateException.class, () -> followerWithOtherType.applyDelta(ByteBuffer.Wrap(bytes)));
		assertSame(existing, followerWithOtherType.getBean());
		assertEquals(123, existing.getInt_1());

		// 目标当前为 EmptyBean（类型分歧），同样必须拒绝
		var followerEmpty = new BValue.DynamicBean_dynamic14();
		assertThrows(IllegalStateException.class, () -> followerEmpty.applyDelta(ByteBuffer.Wrap(bytes)));
		assertTrue(followerEmpty.isEmpty());

		// 正控：目标持有匹配的 demo.Bean1 时，原地应用成功
		var followerMatched = new BValue.DynamicBean_dynamic14();
		var matched = new demo.Bean1();
		matched.setV1(1);
		followerMatched.setBean(matched);
		var matchedIn = ByteBuffer.Wrap(bytes);
		followerMatched.applyDelta(matchedIn);
		assertTrue(matchedIn.isEmpty());
		assertSame(matched, followerMatched.getBean());
		assertEquals(888, matched.getV1());
	}

	private static class ParentBean extends Bean {
		int a;
		long b;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteTag(0, 1, IByteBuffer.INTEGER);
			bb.WriteInt(a);
			bb.WriteTag(1, 2, IByteBuffer.INTEGER);
			bb.WriteLong(b);
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			a = 0;
			b = 0;
			applyDelta(bb);
		}

		@Override
		protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
			switch (varId) {
			case 1 -> a = bb.ReadInt(tag);
			case 2 -> b = bb.ReadLong(tag);
			default -> {
				return super.applyDeltaField(varId, tag, bb);
			}
			}
			return true;
		}
	}

	private static final class ChildBean extends ParentBean {
		String c = "";

		@Override
		protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
			if (varId == 3) {
				c = bb.ReadString(tag);
				return true;
			}
			return super.applyDeltaField(varId, tag, bb);
		}
	}

	@Test
	public void beanInheritanceForwardsApplyDeltaFieldToSuperclass() {
		var child = new ChildBean();
		var beanChange = new BeanChange(0, child);
		beanChange.getVariablesOrNew().put(1, new LogInt(child, 1, null, 11));
		beanChange.getVariablesOrNew().put(3, new LogString(child, 3, null, "child"));
		beanChange.getVariablesOrNew().put(2, new LogLong(child, 2, null, 22L)); // 乱序插入验证编码排序
		beanChange.getVariablesOrNew().put(9, new LogInt(child, 9, null, 99)); // 未知字段

		var out = ByteBuffer.Allocate(128);
		beanChange.encode(out);

		var follower = new ChildBean();
		var in = ByteBuffer.Wrap(out.Copy());
		follower.applyDelta(in);
		assertTrue(in.isEmpty());
		assertEquals(11, follower.a);
		assertEquals(22L, follower.b);
		assertEquals("child", follower.c);
	}

	@Test
	public void tableApplyChangeHandlesPutEditRemoveAndNullEditGuard() {
		var table = new Table1();

		// Put
		var putValue = new BValue();
		putValue.setInt_1(10);
		putValue.setString3("hello");
		var putBytes = ByteBuffer.Allocate(128);
		putBytes.WriteByte(Changes.Record.Put);
		putValue.encode(putBytes);

		var applied = table.applyChange(null, ByteBuffer.Wrap(putBytes.Copy()));
		assertNotNull(applied);
		assertEquals(10, applied.getInt_1());
		assertEquals("hello", applied.getString3());

		// Edit (in-place mutation)
		var editLog = new BeanChange(0, applied);
		editLog.getVariablesOrNew().put(1, new LogInt(applied, 1, null, 20));
		var editBytes = ByteBuffer.Allocate(128);
		editBytes.WriteByte(Changes.Record.Edit);
		editLog.encode(editBytes);

		var edited = table.applyChange(applied, ByteBuffer.Wrap(editBytes.Copy()));
		assertSame(applied, edited);
		assertEquals(20, applied.getInt_1());
		assertEquals("hello", applied.getString3());

		// Empty Edit contains only the root terminator after the state.
		var emptyEditBytes = ByteBuffer.Allocate(16);
		emptyEditBytes.WriteByte(Changes.Record.Edit);
		emptyEditBytes.WriteByte(0);
		assertSame(applied, table.applyChange(applied, ByteBuffer.Wrap(emptyEditBytes.Copy())));
		assertEquals(20, applied.getInt_1());

		// Edit on null previous must fail
		assertThrows(IllegalStateException.class, () -> table.applyChange(null, ByteBuffer.Wrap(editBytes.Copy())));

		// Remove
		var removeBytes = ByteBuffer.Allocate(16);
		removeBytes.WriteByte(Changes.Record.Remove);
		assertNull(table.applyChange(applied, ByteBuffer.Wrap(removeBytes.Copy())));
	}
}

package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector2;
import Zeze.Transaction.Collections.LogBean;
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

/**
 * 验证目标 Bean 驱动的流式增量协议核心不变量：
 * 1) 未知标量、嵌套 Bean、以及 BYTES 长度帧容器字段的前向兼容跳过；
 * 2) 容器帧 tag 校验、截断校验与尾字节残留校验；
 * 3) DynamicBean OP_EDIT 的 expectedSpecialTypeId 类型分歧保护；
 * 4) Bean 继承链上 applyDeltaField 的父类转发；
 * 5) TableX.applyChange 类型安全入口的 Put / Edit / Remove 语义。
 */
@Fast
@NullMarked
public class TestStreamingDeltaApply {
	@Test
	public void unknownScalarNestedBeanAndFramedContainerFieldsAreSkipped() {
		var bb = ByteBuffer.Allocate(256);
		int lastVarId = 0;

		// 已知字段 1: int_1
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

		// 未知字段 8: 嵌套 BEAN（模拟旧版客户端不认识的新 BeanKey 或非帧子结构）
		lastVarId = bb.WriteTag(lastVarId, 8, ByteBuffer.BEAN);
		int nestedVarId = bb.WriteTag(0, 1, ByteBuffer.INTEGER);
		bb.WriteInt(999);
		bb.WriteTag(nestedVarId, 2, ByteBuffer.BYTES);
		bb.WriteString("nested");
		bb.WriteByte(0);

		// 未知字段 9: 帧编码容器增量（BYTES 长度前缀）
		lastVarId = bb.WriteTag(lastVarId, 9, ByteBuffer.BYTES);
		bb.WriteBytes(new byte[]{1, 2, 3, 4, 5, 6, 7});

		// 未知字段 20: 超出 15 间隔的 varId
		bb.WriteTag(lastVarId, 20, ByteBuffer.INTEGER);
		bb.WriteLong(123456789L);

		// 结束标记
		bb.WriteByte(0);

		var target = new BSimple();
		target.setLong2(77L);
		target.setString3("keep");
		var in = ByteBuffer.Wrap(bb.Copy());
		target.applyDelta(in);

		assertTrue(in.isEmpty(), "未知字段跳过后流应完整消费");
		assertEquals(42, target.getInt_1());
		assertEquals(77L, target.getLong2());
		assertEquals("keep", target.getString3());
	}

	@Test
	public void framedContainerDeltaRejectsWrongTagTruncatedAndTrailingBytes() {
		// BSimple varId=4 是 CollOne<BRemoved2>，增量必须使用 BYTES 帧编码
		// 1) 错误的 wire tag (INTEGER 而不是 BYTES)
		var wrongTag = ByteBuffer.Allocate(32);
		wrongTag.WriteTag(0, 4, ByteBuffer.INTEGER);
		wrongTag.WriteInt(1);
		wrongTag.WriteByte(0);
		assertThrows(IllegalStateException.class, () -> new BSimple().applyDelta(ByteBuffer.Wrap(wrongTag.Copy())));

		// 2) 截断的 BYTES 帧（声明长度 10，实际只有 2 字节）
		var truncated = ByteBuffer.Allocate(32);
		truncated.WriteTag(0, 4, ByteBuffer.BYTES);
		truncated.WriteUInt(10);
		truncated.WriteByte(0);
		truncated.WriteByte(0);
		assertThrows(IllegalStateException.class, () -> new BSimple().applyDelta(ByteBuffer.Wrap(truncated.Copy())));

		// 3) 帧内尾部多余字节（CollOne OP_EMPTY=0 仅消费 1 字节，帧声明 3 字节）
		var trailing = ByteBuffer.Allocate(32);
		trailing.WriteTag(0, 4, ByteBuffer.BYTES);
		trailing.WriteBytes(new byte[]{0, 0x5a, 0x5b});
		trailing.WriteByte(0);
		assertThrows(IllegalStateException.class, () -> new BSimple().applyDelta(ByteBuffer.Wrap(trailing.Copy())));
	}

	@Test
	public void dynamicEditRejectsMismatchedTargetTypeWithoutCorruptingTarget() {
		// 构造一个携带 demo.Bean1 expectedTypeId 的 OP_EDIT 增量
		var sourceBean = new demo.Bean1();
		var deltaPayload = ByteBuffer.Allocate(64);
		deltaPayload.WriteByte(LogDynamic.OP_EDIT);
		deltaPayload.WriteLong(BValue.DynamicTypeId_Dynamic14_demo_Bean1);
		var editLog = new LogBean(0, sourceBean);
		editLog.getVariablesOrNew().put(1, new LogInt(sourceBean, 1, null, 888));
		editLog.encode(deltaPayload);
		byte[] bytes = deltaPayload.Copy();

		// 目标当前持有 BSimple（类型分歧），应抛 IllegalStateException 且不污染 BSimple
		var followerWithOtherType = BValue.newDynamicBean_Dynamic14();
		var existing = new BSimple();
		existing.setInt_1(123);
		followerWithOtherType.setBean(existing);
		assertThrows(IllegalStateException.class, () -> followerWithOtherType.applyDelta(ByteBuffer.Wrap(bytes)));
		assertSame(existing, followerWithOtherType.getBean());
		assertEquals(123, existing.getInt_1());

		// 目标当前为 EmptyBean（类型分歧），同样必须拒绝
		var followerEmpty = BValue.newDynamicBean_Dynamic14();
		assertThrows(IllegalStateException.class, () -> followerEmpty.applyDelta(ByteBuffer.Wrap(bytes)));
		assertTrue(followerEmpty.isEmpty());

		// 正控：目标持有匹配的 demo.Bean1 时，原地应用成功
		var followerMatched = BValue.newDynamicBean_Dynamic14();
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
			throw new UnsupportedOperationException();
		}

		@Override
		public void decode(IByteBuffer bb) {
			throw new UnsupportedOperationException();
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
		var logBean = new LogBean(0, child);
		logBean.getVariablesOrNew().put(1, new LogInt(child, 1, null, 11));
		logBean.getVariablesOrNew().put(3, new LogString(child, 3, null, "child"));
		logBean.getVariablesOrNew().put(2, new LogLong(child, 2, null, 22L)); // 乱序插入验证编码排序
		logBean.getVariablesOrNew().put(9, new LogInt(child, 9, null, 99)); // 未知字段

		var out = ByteBuffer.Allocate(128);
		logBean.encode(out);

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
		putBytes.WriteUInt(Changes.Record.Put);
		putValue.encode(putBytes);

		var applied = table.applyChange(null, ByteBuffer.Wrap(putBytes.Copy()));
		assertNotNull(applied);
		assertEquals(10, applied.getInt_1());
		assertEquals("hello", applied.getString3());

		// Edit (in-place mutation)
		var editLog = new LogBean(0, applied);
		editLog.getVariablesOrNew().put(1, new LogInt(applied, 1, null, 20));
		var editBytes = ByteBuffer.Allocate(128);
		editBytes.WriteUInt(Changes.Record.Edit);
		editBytes.WriteUInt(1);
		editLog.encode(editBytes);

		var edited = table.applyChange(applied, ByteBuffer.Wrap(editBytes.Copy()));
		assertSame(applied, edited);
		assertEquals(20, applied.getInt_1());
		assertEquals("hello", applied.getString3());

		// Empty Edit (count == 0) leaves previous untouched
		var emptyEditBytes = ByteBuffer.Allocate(16);
		emptyEditBytes.WriteUInt(Changes.Record.Edit);
		emptyEditBytes.WriteUInt(0);
		assertSame(applied, table.applyChange(applied, ByteBuffer.Wrap(emptyEditBytes.Copy())));
		assertEquals(20, applied.getInt_1());

		// Edit on null previous must fail
		assertThrows(IllegalStateException.class, () -> table.applyChange(null, ByteBuffer.Wrap(editBytes.Copy())));

		// Remove
		var removeBytes = ByteBuffer.Allocate(16);
		removeBytes.WriteUInt(Changes.Record.Remove);
		assertNull(table.applyChange(applied, ByteBuffer.Wrap(removeBytes.Copy())));
	}
}

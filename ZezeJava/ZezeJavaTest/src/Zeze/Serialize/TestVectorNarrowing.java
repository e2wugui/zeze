package Zeze.Serialize;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;

import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Logs.LogQuaternion;
import Zeze.Transaction.Logs.LogVector3;
import Zeze.Transaction.Logs.LogVector3Int;
import Zeze.Transaction.Logs.LogVector4;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 向量窄化解码（IByteBuffer.ReadVector*）与日志回放（LogVector*Value / LogQuaternionValue）
 * 必须投影为精确目标值类型，满足 Vector* 的精确类 equals/hashCode/isZero 契约。
 */
@Fast
public class TestVectorNarrowing {

	private static void assertExactVector2(Vector2 actual, float x, float y) {
		var expected = new Vector2(x, y);
		assertSame(Vector2.class, actual.getClass());
		assertEquals(expected, actual);
		assertEquals(actual, expected);
		assertEquals(expected.hashCode(), actual.hashCode());
		assertEquals(expected.isZero(), actual.isZero());
	}

	private static void assertExactVector3(Vector3 actual, float x, float y, float z) {
		var expected = new Vector3(x, y, z);
		assertSame(Vector3.class, actual.getClass());
		assertEquals(expected, actual);
		assertEquals(actual, expected);
		assertEquals(expected.hashCode(), actual.hashCode());
		assertEquals(expected.isZero(), actual.isZero());
	}

	private static void assertExactVector4(Vector4 actual, float x, float y, float z, float w) {
		var expected = new Vector4(x, y, z, w);
		assertSame(Vector4.class, actual.getClass());
		assertEquals(expected, actual);
		assertEquals(actual, expected);
		assertEquals(expected.hashCode(), actual.hashCode());
		assertEquals(expected.isZero(), actual.isZero());
	}

	private static void assertExactVector2Int(Vector2Int actual, int x, int y) {
		var expected = new Vector2Int(x, y);
		assertSame(Vector2Int.class, actual.getClass());
		assertEquals(expected, actual);
		assertEquals(actual, expected);
		assertEquals(expected.hashCode(), actual.hashCode());
		assertEquals(expected.isZero(), actual.isZero());
	}

	private static IByteBuffer[] buffersOf(ByteBuffer encoded) {
		return new IByteBuffer[]{
				ByteBuffer.Wrap(encoded.Copy()),
				NioByteBuffer.Wrap(encoded.Copy()),
		};
	}

	@Test
	public void testDecodeVector2NarrowingReturnsExactType() {
		var bb3 = ByteBuffer.Allocate();
		bb3.WriteVector3(new Vector3(1.5f, 2.5f, 9.0f));
		for (var buf : buffersOf(bb3)) {
			var v = buf.ReadVector2(ByteBuffer.VECTOR3);
			assertExactVector2(v, 1.5f, 2.5f);
			assertTrue(buf.isEmpty());
		}

		// 前两分量全零但 z 非零时，窄化为 Vector2 后 isZero() 必须为 true，且可作为 Map 键命中
		var bb3Zero = ByteBuffer.Allocate();
		bb3Zero.WriteVector3(new Vector3(0, 0, 5.0f));
		for (var buf : buffersOf(bb3Zero)) {
			var v = buf.ReadVector2(ByteBuffer.VECTOR3);
			assertExactVector2(v, 0, 0);
			assertTrue(v.isZero());
			var map = new HashMap<Vector2, String>();
			map.put(v, "hit");
			assertEquals("hit", map.get(Vector2.ZERO));
		}

		var bb4 = ByteBuffer.Allocate();
		bb4.WriteVector4(new Vector4(1.0f, 2.0f, 3.0f, 4.0f));
		for (var buf : buffersOf(bb4)) {
			var v = buf.ReadVector2(ByteBuffer.VECTOR4);
			assertExactVector2(v, 1.0f, 2.0f);
			assertTrue(buf.isEmpty());
		}

		var bb3i = ByteBuffer.Allocate();
		bb3i.WriteVector3Int(new Vector3Int(7, 8, 9));
		for (var buf : buffersOf(bb3i)) {
			var v = buf.ReadVector2(ByteBuffer.VECTOR3INT);
			assertExactVector2(v, 7.0f, 8.0f);
			assertTrue(buf.isEmpty());
		}
	}

	@Test
	public void testDecodeVector3NarrowingReturnsExactType() {
		var bb4 = ByteBuffer.Allocate();
		bb4.WriteVector4(new Vector4(1.0f, 2.0f, 3.0f, 4.0f));
		for (var buf : buffersOf(bb4)) {
			var v = buf.ReadVector3(ByteBuffer.VECTOR4);
			assertExactVector3(v, 1.0f, 2.0f, 3.0f);
			assertTrue(buf.isEmpty());
		}

		var bb4Zero = ByteBuffer.Allocate();
		bb4Zero.WriteVector4(new Vector4(0, 0, 0, 7.0f));
		for (var buf : buffersOf(bb4Zero)) {
			var v = buf.ReadVector3(ByteBuffer.VECTOR4);
			assertExactVector3(v, 0, 0, 0);
			assertTrue(v.isZero());
		}
	}

	@Test
	public void testDecodeVector2IntNarrowingReturnsExactType() {
		var bb3i = ByteBuffer.Allocate();
		bb3i.WriteVector3Int(new Vector3Int(3, 4, 5));
		for (var buf : buffersOf(bb3i)) {
			var v = buf.ReadVector2Int(ByteBuffer.VECTOR3INT);
			assertExactVector2Int(v, 3, 4);
			assertTrue(buf.isEmpty());
		}

		var bb3iZero = ByteBuffer.Allocate();
		bb3iZero.WriteVector3Int(new Vector3Int(0, 0, 5));
		for (var buf : buffersOf(bb3iZero)) {
			var v = buf.ReadVector2Int(ByteBuffer.VECTOR3INT);
			assertExactVector2Int(v, 0, 0);
			assertTrue(v.isZero());
		}

		var bb3 = ByteBuffer.Allocate();
		bb3.WriteVector3(new Vector3(3.9f, -4.9f, 5.5f));
		for (var buf : buffersOf(bb3)) {
			var v = buf.ReadVector2Int(ByteBuffer.VECTOR3);
			assertExactVector2Int(v, 3, -4);
			assertTrue(buf.isEmpty());
		}

		var bb4 = ByteBuffer.Allocate();
		bb4.WriteVector4(new Vector4(6.2f, 7.8f, 8.1f, 9.4f));
		for (var buf : buffersOf(bb4)) {
			var v = buf.ReadVector2Int(ByteBuffer.VECTOR4);
			assertExactVector2Int(v, 6, 7);
			assertTrue(buf.isEmpty());
		}
	}

	@SuppressWarnings("unused")
	private static final class Holder {
		Vector3 v3;
		Vector3Int v3i;
		Vector4 v4;
		Quaternion q;
	}

	private static VarHandle vh(String name, Class<?> type) {
		try {
			return MethodHandles.lookup().findVarHandle(Holder.class, name, type);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	private static ByteBuffer encode(Zeze.Transaction.Change change) {
		var bb = ByteBuffer.Allocate();
		change.encode(bb);
		return bb;
	}

	@Test
	public void testLogVectorNarrowingReturnsExactType() {
		var bean = new EmptyBean();
		var logV3 = new LogVector3(bean, 1, vh("v3", Vector3.class), new Vector3(1.5f, 2.5f, 3.5f));
		assertExactVector2(encode(logV3).ReadVector2(logV3.wireType()), 1.5f, 2.5f);
		assertExactVector2Int(encode(logV3).ReadVector2Int(logV3.wireType()), 1, 2);

		var logV3Zero = new LogVector3(bean, 1, vh("v3", Vector3.class), new Vector3(0, 0, 9.0f));
		assertTrue(encode(logV3Zero).ReadVector2(logV3Zero.wireType()).isZero());
		assertTrue(encode(logV3Zero).ReadVector2Int(logV3Zero.wireType()).isZero());

		var logV3i = new LogVector3Int(bean, 2, vh("v3i", Vector3Int.class), new Vector3Int(4, 5, 6));
		assertExactVector2(encode(logV3i).ReadVector2(logV3i.wireType()), 4.0f, 5.0f);
		assertExactVector2Int(encode(logV3i).ReadVector2Int(logV3i.wireType()), 4, 5);

		var logV4 = new LogVector4(bean, 3, vh("v4", Vector4.class), new Vector4(1.0f, 2.0f, 3.0f, 4.0f));
		assertExactVector2(encode(logV4).ReadVector2(logV4.wireType()), 1.0f, 2.0f);
		assertExactVector2Int(encode(logV4).ReadVector2Int(logV4.wireType()), 1, 2);
		assertExactVector3(encode(logV4).ReadVector3(logV4.wireType()), 1.0f, 2.0f, 3.0f);

		var logQ = new LogQuaternion(bean, 4, vh("q", Quaternion.class), new Quaternion(1.0f, 2.0f, 3.0f, 4.0f));
		assertExactVector2(encode(logQ).ReadVector2(logQ.wireType()), 1.0f, 2.0f);
		assertExactVector2Int(encode(logQ).ReadVector2Int(logQ.wireType()), 1, 2);
		assertExactVector3(encode(logQ).ReadVector3(logQ.wireType()), 1.0f, 2.0f, 3.0f);
		assertExactVector4(encode(logQ).ReadVector4(logQ.wireType()), 1.0f, 2.0f, 3.0f, 4.0f);
	}
}

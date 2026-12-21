package Zeze.Transaction;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Logs.LogDouble;
import Zeze.Transaction.Logs.LogFloat;
import Zeze.Transaction.Logs.LogLong;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

@Fast
public class TestFloatingDeltaConversions {
	@SuppressWarnings("unused")
	private static final class Holder {
		float f;
		double d;
		long l;
	}

	private static VarHandle vh(String name, Class<?> type) {
		try {
			return MethodHandles.lookup().findVarHandle(Holder.class, name, type);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	public void floatReplayConversionsMatchRecordDecoding() {
		var bean = new EmptyBean();
		var fvh = vh("f", float.class);
		var checks = new ArrayList<Executable>();
		for (float value : new float[]{0.5f, -0.5f, 0x1p40f, -0x1p40f, Float.NaN,
				Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0, -0.0f, 127, -128}) {
			var log = new LogFloat(bean, 1, fvh, value);
			checks.add(() -> verifyConversions(log, ByteBuffer.FLOAT, value != 0, (int)value, (long)value));
		}
		assertAll(checks);
	}

	@Test
	public void doubleReplayConversionsMatchRecordDecoding() {
		var bean = new EmptyBean();
		var dvh = vh("d", double.class);
		var checks = new ArrayList<Executable>();
		for (double value : new double[]{0.5, -0.5, 0x1p40, -0x1p40, Double.NaN,
				Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0, -0.0, 32767, -32768}) {
			var log = new LogDouble(bean, 1, dvh, value);
			checks.add(() -> verifyConversions(log, ByteBuffer.DOUBLE, value != 0, (int)value, (long)value));
		}
		assertAll(checks);
	}

	@Test
	public void integralReplayConversionsKeepTheirLowBits() {
		var bean = new EmptyBean();
		var lvh = vh("l", long.class);
		for (long value : new long[]{0, 1, -1, 0x1_0000_0000L, Long.MIN_VALUE, Long.MAX_VALUE}) {
			verifyConversions(new LogLong(bean, 1, lvh, value), ByteBuffer.INTEGER, value != 0, (int)value, (long)value);
		}
	}

	private static void verifyConversions(Change log, int type, boolean bool, int narrowed, long wide) {
		assertEquals(type, log.wireType());
		var encoded = ByteBuffer.Allocate();
		log.encode(encoded);
		var bytes = encoded.Copy();
		assertAll(log.toString(),
				() -> assertEquals(bool, ByteBuffer.Wrap(bytes).ReadBool(type)),
				() -> assertEquals((byte)narrowed, ByteBuffer.Wrap(bytes).ReadByte(type)),
				() -> assertEquals((short)narrowed, ByteBuffer.Wrap(bytes).ReadShort(type)),
				() -> assertEquals(narrowed, ByteBuffer.Wrap(bytes).ReadInt(type)),
				() -> assertEquals(wide, ByteBuffer.Wrap(bytes).ReadLong(type)));
	}
}

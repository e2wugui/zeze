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
public class TestFloatingLogConversions {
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
		assertEquals(0, new LogFloat(bean, 1, fvh, -0.5f).intValue());
		assertEquals(Integer.MAX_VALUE, new LogFloat(bean, 1, fvh, 0x1p40f).intValue());
		assertEquals(true, new LogFloat(bean, 1, fvh, Float.NaN).booleanValue());
		var checks = new ArrayList<Executable>();
		for (float value : new float[]{0.5f, -0.5f, 0x1p40f, -0x1p40f, Float.NaN,
				Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0, -0.0f, 127, -128}) {
			var log = new LogFloat(bean, 1, fvh, value);
			checks.add(() -> verifyConversions(log, ByteBuffer.FLOAT));
		}
		assertAll(checks);
	}

	@Test
	public void doubleReplayConversionsMatchRecordDecoding() {
		var bean = new EmptyBean();
		var dvh = vh("d", double.class);
		assertEquals(0L, new LogDouble(bean, 1, dvh, Double.NaN).longValue());
		assertEquals(Integer.MIN_VALUE, new LogDouble(bean, 1, dvh, Double.NEGATIVE_INFINITY).intValue());
		assertEquals(false, new LogDouble(bean, 1, dvh, -0.0).booleanValue());
		var checks = new ArrayList<Executable>();
		for (double value : new double[]{0.5, -0.5, 0x1p40, -0x1p40, Double.NaN,
				Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0, -0.0, 32767, -32768}) {
			var log = new LogDouble(bean, 1, dvh, value);
			checks.add(() -> verifyConversions(log, ByteBuffer.DOUBLE));
		}
		assertAll(checks);
	}

	@Test
	public void integralReplayConversionsKeepTheirLowBits() {
		var bean = new EmptyBean();
		var lvh = vh("l", long.class);
		assertEquals(-1, new LogLong(bean, 1, lvh, Long.MAX_VALUE).intValue());
		assertEquals(0, new LogLong(bean, 1, lvh, 0x1_0000_0000L).intValue());
		for (long value : new long[]{0, 1, -1, 0x1_0000_0000L, Long.MIN_VALUE, Long.MAX_VALUE}) {
			verifyConversions(new LogLong(bean, 1, lvh, value), ByteBuffer.INTEGER);
		}
	}

	private static void verifyConversions(Log log, int type) {
		var encoded = ByteBuffer.Allocate();
		log.encode(encoded);
		var bytes = encoded.Copy();
		assertAll(log.toString(),
				() -> assertEquals(ByteBuffer.Wrap(bytes).ReadBool(type), log.booleanValue()),
				() -> assertEquals(ByteBuffer.Wrap(bytes).ReadByte(type), log.byteValue()),
				() -> assertEquals(ByteBuffer.Wrap(bytes).ReadShort(type), log.shortValue()),
				() -> assertEquals(ByteBuffer.Wrap(bytes).ReadInt(type), log.intValue()),
				() -> assertEquals(ByteBuffer.Wrap(bytes).ReadLong(type), log.longValue()));
	}
}

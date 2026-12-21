package Zeze.Transaction;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.math.BigDecimal;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.BeanChange;
import Zeze.Transaction.Logs.LogDecimal;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * LogDecimal 增量编码写全精度字符串，applyDelta 必须原样还原而不受 DECIMAL128（34位）截断。
 */
@Fast
public class TestLogDecimalPrecision {
	private static final class DecimalBean extends Bean {
		BigDecimal value = BigDecimal.ZERO;
		private static final VarHandle VH;

		static {
			try {
				VH = MethodHandles.lookup().findVarHandle(DecimalBean.class, "value", BigDecimal.class);
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			bb.SkipUnknownField(IByteBuffer.BEAN);
		}

		@Override
		protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
			if (varId == 1) {
				value = new BigDecimal(bb.ReadString(tag));
				return true;
			}
			return false;
		}
	}

	private static BigDecimal roundTrip(BigDecimal origin) {
		var source = new DecimalBean();
		var root = new BeanChange(0, source);
		root.getVariablesOrNew().put(1, new LogDecimal(source, 1, DecimalBean.VH, origin));
		var encoded = ByteBuffer.Allocate();
		root.encode(encoded);
		var target = new DecimalBean();
		target.applyDelta(encoded);
		Assertions.assertTrue(encoded.isEmpty());
		return target.value;
	}

	@Test
	public void testBeyondDecimal128Precision() {
		var origin = new BigDecimal("123456789012345678901234567890123456789012345");
		Assertions.assertEquals(origin, roundTrip(origin));
	}

	@Test
	public void testScalePreservedWithinPrecision() {
		Assertions.assertEquals(new BigDecimal("1.100"), roundTrip(new BigDecimal("1.100")));
		Assertions.assertEquals(new BigDecimal("100"), roundTrip(new BigDecimal("100")));
	}
}

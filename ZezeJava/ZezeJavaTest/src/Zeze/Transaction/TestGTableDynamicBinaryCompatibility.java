package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import java.util.HexFormat;

import Zeze.Serialize.ByteBuffer;
import demo.ModuleGTable.BValue;
import demo.ModuleGTable.BValue2;
import demo.ModuleGTable.Bean1;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestGTableDynamicBinaryCompatibility {

	@Test
	public void unknownDynamicTablesCanBeSkippedByOlderSchema() {
		var value = new BValue();
		var integerColumnValue = new BValue.DynamicBean_gTable3();
		var firstBean = new Bean1();
		firstBean.setIntVar(17);
		integerColumnValue.setBean(firstBean);
		value.getGTable3().put(1, 2, integerColumnValue);
		var stringColumnValue = new BValue.DynamicBean_gTable4();
		var secondBean = new Bean1();
		secondBean.setIntVar(29);
		stringColumnValue.setBean(secondBean);
		value.getGTable4().put(3, "tail", stringColumnValue);
		var buffer = ByteBuffer.Allocate();
		value.encode(buffer);

		var input = ByteBuffer.Wrap(buffer.Copy());
		assertDoesNotThrow(() -> new EmptyBean().decode(input));
		assertTrue(input.isEmpty(), "An older schema must skip both complete dynamic tables");

		var known = new BValue();
		known.decode(buffer);
		assertTrue(buffer.isEmpty());
		assertEquals(17, ((Bean1)requireNonNull(known.getGTable3().get(1, 2)).getBean()).getIntVar());
		assertEquals(29, ((Bean1)requireNonNull(known.getGTable4().get(3, "tail")).getBean()).getIntVar());
	}

	@Test
	public void dynamicTablesRoundTripWithTheirConcreteBeans() {
		var value = new BValue();
		var dynamic = new BValue.DynamicBean_gTable3();
		var bean = new Bean1();
		bean.setIntVar(17);
		dynamic.setBean(bean);
		value.getGTable3().put(1, 2, dynamic);
		var buffer = ByteBuffer.Allocate();
		value.encode(buffer);

		var input = ByteBuffer.Wrap(buffer.Copy());
		var decoded = new BValue();
		decoded.decode(input);
		assertTrue(input.isEmpty());
		assertEquals(17, ((Bean1)requireNonNull(decoded.getGTable3().get(1, 2)).getBean()).getIntVar());
	}

	@Test
	public void dynamicRowRejectsLegacyBeanTagBeforeReadingEntries() {
		// MAP<int, BEAN>, key 2, dynamic type -7194090735740848088, intVar 47.
		var input = ByteBuffer.Wrap(HexFormat.of().parseHex("15060102801c2974977e3cf828102f0000"));
		var row = new BValue().getGTable3().getPMap2().createValue();
		assertThrows(IllegalStateException.class, () -> row.decode(input));
		assertEquals(2, input.ReadIndex);
	}

	@Test
	public void beanRowRejectsDynamicTagEvenForEmptyMap() {
		var input = ByteBuffer.Allocate();
		input.WriteTag(0, 1, ByteBuffer.MAP);
		input.WriteMapType(0, ByteBuffer.INTEGER, ByteBuffer.DYNAMIC);
		input.WriteByte(0);
		var row = new BValue2().getGTable().getPMap2().createValue();
		assertThrows(IllegalStateException.class, () -> row.decode(input));
		assertEquals(2, input.ReadIndex);
	}
}

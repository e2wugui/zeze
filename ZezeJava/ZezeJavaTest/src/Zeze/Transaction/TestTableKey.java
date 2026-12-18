package Zeze.Transaction;

import demo.Module1.Key;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

@Fast
@NullMarked
public class TestTableKey {
	static Stream<Arguments> comparisons() {
		return Stream.of(
				Arguments.of(1, 1, 1, 0),
				Arguments.of(1, 2, 1, -1),
				Arguments.of(9, 3, 1, -1),
				Arguments.of(1L, 1, 1L, 0),
				Arguments.of(1L, 1, 2L, -1),
				Arguments.of(false, 1, true, -1),
				Arguments.of(1, 1, 2, -1),
				Arguments.of(new Key((short)1, ""), 1, new Key((short)1, ""), 0),
				Arguments.of(new Key((short)1, ""), 1, new Key((short)2, ""), -1));
	}

	@ParameterizedTest(name = "table 1 key {0} vs table {1} key {2}")
	@MethodSource("comparisons")
	void tableIdTakesPrecedenceOverKey(Object left, int rightTable, Object right, int expected) {
		var a = new TableKey(1, left);
		var b = new TableKey(rightTable, right);
		Assertions.assertEquals(expected, Integer.signum(a.compareTo(b)));
		Assertions.assertEquals(-expected, Integer.signum(b.compareTo(a)));
	}
}

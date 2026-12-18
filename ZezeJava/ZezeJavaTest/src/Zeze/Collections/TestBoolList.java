package Zeze.Collections;

import static java.util.Objects.requireNonNull;

import Zeze.Collections.BoolList;
import java.util.BitSet;
import Zeze.Transaction.Procedure;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class TestBoolList {
	@BeforeEach
	public void before() throws Exception {
		App.Instance.Start();
	}

	@Test
	public void testBoolList() throws Exception {
		var list = requireNonNull(App.Instance.BoolListModule).open("myBoolListTest");
		var app = App.Instance.getZeze();
		var expected = new BitSet(1024);
		try {
			assertBits(list, expected);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (int i = 0; i < 1024; ++i)
					list.set(i);
				return Procedure.Success;
			}, "bits.setAll").call());
			expected.set(0, 1024);
			assertBits(list, expected);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (int i = 0; i < 1024; ++i)
					list.clear(i);
				return Procedure.Success;
			}, "bits.clearAll").call());
			expected.clear();
			assertBits(list, expected);

			// 跨过 long 和记录边界，不能让同一字、同一记录中的不同下标互相覆盖。
			for (int i : new int[]{0, 2, 63, 65, 127, 128, 511, 513, 1023})
				expected.set(i);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				expected.stream().forEach(list::set);
				return Procedure.Success;
			}, "bits.sparse").call());
			assertBits(list, expected);
			Assertions.assertEquals(Procedure.LogicError, app.newProcedure(() -> {
				list.clear(511);
				list.set(512);
				return Procedure.LogicError;
			}, "bits.rollback").call());
			assertBits(list, expected);
		} finally {
			app.checkpointRun();
			list.clearAll();
		}
	}

	private static void assertBits(BoolList list, BitSet expected) {
		var actual = new BitSet(1024);
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			for (int i = 0; i < 1024; ++i)
				actual.set(i, list.get(i));
			return Procedure.Success;
		}, "bits.read").call());
		Assertions.assertEquals(expected, actual);
	}
}

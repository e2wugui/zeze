package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import harness.Fast;
import org.junit.jupiter.api.Test;
import Zeze.BMyBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;

@Fast
@NullMarked
public class TestBegin {
	private final BMyBean bean = new BMyBean();

	@BeforeEach
	void begin() {
		Transaction.create(new Locks()).begin();
		Assertions.assertEquals(0, bean.getI());
		bean.setI(1);
		Assertions.assertEquals(1, bean.getI());
	}

	@AfterEach
	void destroy() {
		Transaction.destroy();
	}

	private static Transaction current() {
		return java.util.Objects.requireNonNull(Transaction.getCurrent());
	}

	private void beginChild() {
		current().begin();
		Assertions.assertEquals(1, bean.getI());
		bean.setI(2);
		Assertions.assertEquals(2, bean.getI());
	}

	@Test
	public final void testRollback() {
		current().rollback();
		Assertions.assertEquals(0, bean.getI());
	}

	@Test
	public final void testCommit() {
		// 外层 commit 只保留日志；最终发布由 perform 完成。
		current().commit();
		Assertions.assertEquals(1, bean.getI());
	}

	@Test
	public final void testNestRollback() {
		beginChild();
		current().rollback();
		Assertions.assertEquals(1, bean.getI());
		current().commit();
		Assertions.assertEquals(1, bean.getI());
	}

	@Test
	public final void testNestCommit() {
		beginChild();
		current().commit();
		Assertions.assertEquals(2, bean.getI());
		current().commit();
		Assertions.assertEquals(2, bean.getI());
	}

	@Test
	void parentRollbackDiscardsCommittedChild() {
		beginChild();
		current().commit();
		Assertions.assertEquals(2, bean.getI());
		current().rollback();
		Assertions.assertEquals(0, bean.getI());
	}
}

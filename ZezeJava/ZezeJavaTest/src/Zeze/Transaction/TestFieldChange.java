package Zeze.Transaction;

import java.lang.invoke.MethodHandles;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.BeanChange;
import Zeze.Transaction.Logs.LogInt;
import Zeze.Transaction.Logs.LogString;
import com.alibaba.fastjson2.JSONObject;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestFieldChange {
	private static final class Holder extends EmptyBean {
		int number;
		String text = "";
	}

	@Test
	public void nestedWritesReplaceSharedLogOnlyOnMerge() throws ReflectiveOperationException {
		var bean = new Holder();
		var vh = MethodHandles.lookup().findVarHandle(Holder.class, "number", int.class);
		var parent = new Savepoint();
		var initial = new LogInt(bean, 1, vh, 3);
		parent.putLog(initial);
		var child = parent.beginSavepoint();
		long key = initial.getLogKey();
		assertSame(initial, child.getLog(key));
		var update = new LogInt(bean, 1, vh, 7);
		child.putLog(update);
		var nested = child.beginSavepoint();
		nested.putLog(new LogInt(bean, 1, vh, 9));
		child.mergeRollbackFrom(nested);
		assertSame(update, child.getLog(key));
		assertSame(initial, parent.getLog(key));
		parent.mergeCommitFrom(child);
		assertSame(update, parent.getLog(key));
		assertEquals(0, bean.number);
		parent.commit();
		assertEquals(7, bean.number);

		var root = new BeanChange(0, bean);
		root.addChild(bean, update);
		var bb = ByteBuffer.Allocate();
		root.encode(bb);
		assertArrayEquals(new byte[]{0x10, 7, 0}, bb.Copy());
	}

	@Test
	public void stringAndStagedJsonCommitAndEncodeCurrentText() throws ReflectiveOperationException {
		var bean = new Holder();
		var vh = MethodHandles.lookup().findVarHandle(Holder.class, "text", String.class);
		for (Object value : new Object[]{"plain", new JSONObject()}) {
			var log = new LogString(bean, 2, vh, value);
			assertSame(value, log.getValue());
			if (value instanceof JSONObject json)
				json.put("n", 7);
			var expected = value instanceof String ? "plain" : "{\"n\":7}";
			assertEquals(expected, log.stringValue());
			log.commit();
			assertEquals(expected, bean.text);
			var bb = ByteBuffer.Allocate();
			log.encode(bb);
			assertEquals(expected, bb.ReadString(log.wireType()));
			assertTrue(bb.isEmpty());
		}
	}
}

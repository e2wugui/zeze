package Zeze.Serialize;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.RawBean;
import harness.Fast;
import demo.Module1.BValue;

@Fast
public class TestRawBean {
	@Test
	public void testBasic() {
		var b1 = new BValue();
		b1.setInt_1(123);
		b1.setString3("abc");
		var bin = new Binary(b1);

		var rb1 = new RawBean(b1.typeId(), bin);
		var bb = ByteBuffer.encode(rb1);

		var rb2 = new RawBean(rb1.typeId());
		rb2.decode(bb);
		assertTrue(bb.isEmpty());
		assertEquals(rb1, rb2);

		var rb3 = new RawBean(rb1.typeId());
		var raw = ByteBuffer.Wrap(bin);
		rb3.decode(raw);
		assertTrue(raw.isEmpty());
		assertEquals(rb1, rb3);

		var b2 = new BValue();
		var payload = ByteBuffer.Wrap(rb2.getRawData());
		b2.decode(payload);
		assertTrue(payload.isEmpty());
		assertEquals(b1, b2);
	}
}

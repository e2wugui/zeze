package Zeze.Arch;

import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.PerfCounter;
import Zeze.Util.ZezeCounter;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
@ForkedJvm // snapshotAndReset 只能消费本进程的统计，不能清除并行测试的数据。
public class TestLinkdSendStreamLength {
	@Test
	public void malformedLengthsDoNotEscapeStatistics() throws Exception {
		System.setProperty("ZezeCounter", PerfCounter.class.getName());
		var counter = assertInstanceOf(PerfCounter.class, ZezeCounter.instance);
		var count = LinkdProvider.class.getDeclaredMethod("countSendStream", Binary.class);
		count.setAccessible(true);
		for (int size : new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE - 11, -1, 1, 0}) {
			var bb = ByteBuffer.Allocate();
			bb.WriteInt4s(10, 20);
			bb.WriteInt4(3);
			bb.Append(new byte[]{1, 2, 3});
			bb.WriteInt4s(1, 2);
			bb.WriteInt4(size);
			count.invoke(null, new Binary(bb));
			var report = counter.snapshotAndReset().formattedLog();
			assertTrue(report.contains(Protocol.makeTypeId(10, 20) + ": 0K = 1 * 15B"), report);
			var tail = Protocol.makeTypeId(1, 2) + ": ";
			if (size == 0)
				assertTrue(report.contains(tail + "0K = 1 * 12B"), report);
			else
				assertFalse(report.contains(tail), report);
		}
	}
}

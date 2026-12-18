package Zeze.Util;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Net.BufferCodec;
import Zeze.Net.Codec;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.ZstdFactory;
import java.util.Random;

@Fast
public class TestZstdFactory {

	// N-?缺陷: ZstdCompressStream.close() 委托基类close()，基类用 DummyBufferPool 的0长缓冲写帧尾，
	// native越过数组末端写完后又被 OutputStream.write 边界检查抛 IndexOutOfBoundsException，
	// TcpSocket.realClose 里的 codec.close() 每次都会中招。修复: close() 直接 freeCStream 只释放
	// native上下文；帧不收尾是既有线格式，流式解码端兼容（见 flush 后的往返断言）。
	@Test
	public final void testCompressStreamClose() {
		checkClose(1000, 1234, true);
		ZstdFactory.newCompressStream().close();
		ZstdFactory.newDecompressStream().close();
	}

	@Test
	public final void testDecompressStreamClose() {
		checkClose(500, 4321, false);
		ZstdFactory.newDecompressStream().close();
	}

	private static void checkClose(int size, int seed, boolean checkCompressor) {
		var data = new byte[size];
		new Random(seed).nextBytes(data);
		var compressed = new BufferCodec();
		try (var stream = ZstdFactory.newCompressStream()) {
			stream.compress(data, 0, data.length, (Codec)compressed);
			stream.flush((Codec)compressed);
			stream.close();
			if (checkCompressor) {
				stream.close();
				Assertions.assertThrows(IllegalStateException.class,
						() -> stream.compress(data, 0, data.length, (Codec)compressed));
			}
		}
		var encoded = compressed.getBuffer();
		var decoded = new BufferCodec();
		try (var stream = ZstdFactory.newDecompressStream()) {
			stream.decompress(encoded.Bytes, encoded.ReadIndex, encoded.size(), (Codec)decoded);
			stream.close();
			stream.close();
			Assertions.assertEquals(ByteBuffer.Wrap(data), decoded.getBuffer());
			if (!checkCompressor)
				Assertions.assertThrows(IllegalStateException.class,
						() -> stream.decompress(encoded.Bytes, encoded.ReadIndex, encoded.size(), (Codec)decoded));
		}
	}
}

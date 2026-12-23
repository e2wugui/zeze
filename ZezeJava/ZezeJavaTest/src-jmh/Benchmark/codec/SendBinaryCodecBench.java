package Benchmark.codec;

import Zeze.Arch.Beans.BSend;
import Zeze.Serialize.ByteBuffer;
import com.google.flatbuffers.FlatBufferBuilder;
import com.google.protobuf.CodedOutputStream;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** 场景二：Binary 包装协议（真实 Zeze.Arch.Beans.BSend，固定载荷大小）跨框架编解码基准。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SendBinaryCodecBench {
	@Param({"0", "64", "1024", "16384", "65536", "131072"})
	public int size;

	private CodecFixtures.RawSend raw;
	private BSend zeze;
	private codecbench.proto.Send protoMsg;
	private int zezeExactSize;
	private byte[] zezeBytes;
	private byte[] protoBytes;
	private java.nio.ByteBuffer fbReadBuf;
	private ByteBuffer reusableZezeBuf;
	private byte[] reusableProtoBytes;
	private FlatBufferBuilder reusableFbBuilder;
	private long expectedChecksum;

	@Setup(Level.Trial)
	public void setup() throws Exception {
		raw = CodecFixtures.createSend(size, 1);
		expectedChecksum = CodecFixtures.checksumSend(raw);

		zeze = CodecFixtures.buildZezeSend(raw);
		zeze.preAllocSize(16);

		var bb = ByteBuffer.encode(zeze);
		zezeExactSize = bb.WriteIndex;
		zezeBytes = bb.Copy();

		protoMsg = CodecFixtures.buildProtoSend(raw);
		protoBytes = protoMsg.toByteArray();

		reusableZezeBuf = ByteBuffer.Allocate(zezeExactSize + 64);
		reusableProtoBytes = new byte[protoBytes.length + 64];
		reusableFbBuilder = new FlatBufferBuilder(size + 64);

		CodecFixtures.encodeFlatBuffersSend(reusableFbBuilder, raw);
		fbReadBuf = java.nio.ByteBuffer.wrap(reusableFbBuilder.sizedByteArray());

		// 校验往返一致性
		if (ZezeExactSize.exactSize(zeze) != zezeExactSize)
			throw new IllegalStateException("Send(" + size + ") ZezeExactSize mismatch");
		if (decodeZezeReadAll() != expectedChecksum)
			throw new IllegalStateException("Send(" + size + ") Zeze checksum mismatch");
		if (decodeProtobufReadAll() != expectedChecksum)
			throw new IllegalStateException("Send(" + size + ") Protobuf checksum mismatch");
		if (decodeFlatBuffersReadAllFields() != expectedChecksum)
			throw new IllegalStateException("Send(" + size + ") FlatBuffers readAll checksum mismatch");
		if (CodecFixtures.checksumSend(decodeFlatBuffersMaterialize()) != expectedChecksum)
			throw new IllegalStateException("Send(" + size + ") FlatBuffers materialize checksum mismatch");
	}

	// ---- Encode ----

	@Benchmark
	public ByteBuffer encodeZezeDefault() {
		return ByteBuffer.encode(zeze);
	}

	@Benchmark
	public ByteBuffer encodeZezeKnownSize() {
		var bb = ByteBuffer.Allocate(zezeExactSize);
		zeze.encode(bb);
		return bb;
	}

	@Benchmark
	public ByteBuffer encodeZezeExactCalc() {
		int s = ZezeExactSize.exactSize(zeze);
		return ZezeExactSize.encodeExact(zeze, s);
	}

	@Benchmark
	public byte[] encodeZezeExactArray() {
		return ByteBuffer.encode(zeze).CopyIf();
	}

	@Benchmark
	public int encodeZezeReused() {
		reusableZezeBuf.Reset();
		zeze.encode(reusableZezeBuf);
		return reusableZezeBuf.WriteIndex;
	}

	@Benchmark
	public byte[] encodeProtobufCached() {
		return protoMsg.toByteArray();
	}

	@Benchmark
	public byte[] buildEncodeProtobuf() {
		return CodecFixtures.buildProtoSend(raw).toByteArray();
	}

	@Benchmark
	public int encodeProtobufReused() throws IOException {
		var out = CodedOutputStream.newInstance(reusableProtoBytes);
		protoMsg.writeTo(out);
		return out.getTotalBytesWritten();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersOwned() {
		var fb = new FlatBufferBuilder(size + 64);
		CodecFixtures.encodeFlatBuffersSend(fb, raw);
		return fb.dataBuffer();
	}

	@Benchmark
	public byte[] buildEncodeFlatBuffersExactArray() {
		var fb = new FlatBufferBuilder(size + 64);
		CodecFixtures.encodeFlatBuffersSend(fb, raw);
		return fb.sizedByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersReused() {
		reusableFbBuilder.clear();
		CodecFixtures.encodeFlatBuffersSend(reusableFbBuilder, raw);
		return reusableFbBuilder.dataBuffer();
	}

	// ---- Decode ----

	@Benchmark
	public long decodeZezeReadAll() {
		var b = new BSend();
		b.decode(ByteBuffer.Wrap(zezeBytes));
		return CodecFixtures.checksumSend(b);
	}

	@Benchmark
	public long decodeProtobufReadAll() throws IOException {
		var m = codecbench.proto.Send.parseFrom(protoBytes);
		return CodecFixtures.checksumSend(m);
	}

	@Benchmark
	public long decodeFlatBuffersReadOneField() {
		return codecbench.fb.Send.getRootAsSend(fbReadBuf).protocolType();
	}

	@Benchmark
	public long decodeFlatBuffersReadAllFields() {
		return CodecFixtures.checksumSend(codecbench.fb.Send.getRootAsSend(fbReadBuf));
	}

	@Benchmark
	public CodecFixtures.RawSend decodeFlatBuffersMaterialize() {
		return CodecFixtures.materializeFlatBuffersSend(codecbench.fb.Send.getRootAsSend(fbReadBuf));
	}
}

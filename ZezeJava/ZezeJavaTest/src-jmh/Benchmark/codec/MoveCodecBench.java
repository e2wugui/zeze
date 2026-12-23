package Benchmark.codec;

import Zeze.Serialize.ByteBuffer;
import codecbench.zeze.BMove;
import com.google.flatbuffers.FlatBufferBuilder;
import com.google.protobuf.CodedOutputStream;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** 场景一：简单基本类型（Move 高频小协议）跨框架编解码基准。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class MoveCodecBench {
	private CodecFixtures.RawMove raw;
	private BMove zezeBean;
	private BMove.Data zezeData;
	private codecbench.proto.Move protoMsg;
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
		raw = CodecFixtures.defaultMove();
		expectedChecksum = CodecFixtures.checksumMove(raw);

		zezeBean = CodecFixtures.buildZezeMoveBean(raw);
		zezeData = CodecFixtures.buildZezeMoveData(raw);
		zezeBean.preAllocSize(16);
		zezeData.preAllocSize(16);

		var bb = ByteBuffer.encode(zezeData);
		zezeExactSize = bb.WriteIndex;
		zezeBytes = bb.Copy();

		protoMsg = CodecFixtures.buildProtoMove(raw);
		protoBytes = protoMsg.toByteArray();

		reusableZezeBuf = ByteBuffer.Allocate(Math.max(64, zezeExactSize + 16));
		reusableProtoBytes = new byte[Math.max(64, protoBytes.length + 16)];
		reusableFbBuilder = new FlatBufferBuilder(128);

		CodecFixtures.encodeFlatBuffersMove(reusableFbBuilder, raw);
		fbReadBuf = java.nio.ByteBuffer.wrap(reusableFbBuilder.sizedByteArray());

		// 校验往返一致性
		if (ZezeExactSize.exactSize(zezeData) != zezeExactSize)
			throw new IllegalStateException("Move ZezeExactSize mismatch");
		if (decodeZezeDataReadAll() != expectedChecksum)
			throw new IllegalStateException("Move Zeze Data checksum mismatch");
		if (decodeZezeBeanReadAll() != expectedChecksum)
			throw new IllegalStateException("Move Zeze Bean checksum mismatch");
		if (decodeProtobufReadAll() != expectedChecksum)
			throw new IllegalStateException("Move Protobuf checksum mismatch");
		if (decodeFlatBuffersReadAllFields() != expectedChecksum)
			throw new IllegalStateException("Move FlatBuffers readAll checksum mismatch");
		if (CodecFixtures.checksumMove(decodeFlatBuffersMaterialize()) != expectedChecksum)
			throw new IllegalStateException("Move FlatBuffers materialize checksum mismatch");
	}

	// ---- Encode (prebuilt / repeated) ----

	@Benchmark
	public ByteBuffer encodeZezeDataDefault() {
		return ByteBuffer.encode(zezeData);
	}

	@Benchmark
	public ByteBuffer encodeZezeDataKnownSize() {
		var bb = ByteBuffer.Allocate(zezeExactSize);
		zezeData.encode(bb);
		return bb;
	}

	@Benchmark
	public ByteBuffer encodeZezeDataExactCalc() {
		int size = ZezeExactSize.exactSize(zezeData);
		return ZezeExactSize.encodeExact(zezeData, size);
	}

	@Benchmark
	public byte[] encodeZezeDataExactArray() {
		return ByteBuffer.encode(zezeData).CopyIf();
	}

	@Benchmark
	public int encodeZezeDataReused() {
		reusableZezeBuf.Reset();
		zezeData.encode(reusableZezeBuf);
		return reusableZezeBuf.WriteIndex;
	}

	@Benchmark
	public ByteBuffer encodeZezeBeanDefault() {
		return ByteBuffer.encode(zezeBean);
	}

	@Benchmark
	public ByteBuffer encodeZezeBeanKnownSize() {
		var bb = ByteBuffer.Allocate(zezeExactSize);
		zezeBean.encode(bb);
		return bb;
	}

	@Benchmark
	public byte[] encodeProtobufCached() {
		return protoMsg.toByteArray();
	}

	@Benchmark
	public int encodeProtobufReused() throws IOException {
		var out = CodedOutputStream.newInstance(reusableProtoBytes);
		protoMsg.writeTo(out);
		return out.getTotalBytesWritten();
	}

	// ---- Build + Encode (fair first-encode from neutral POJO) ----

	@Benchmark
	public ByteBuffer buildEncodeZezeData() {
		return ByteBuffer.encode(CodecFixtures.buildZezeMoveData(raw));
	}

	@Benchmark
	public ByteBuffer buildEncodeZezeBean() {
		return ByteBuffer.encode(CodecFixtures.buildZezeMoveBean(raw));
	}

	@Benchmark
	public byte[] buildEncodeProtobuf() {
		return CodecFixtures.buildProtoMove(raw).toByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersOwned() {
		var fb = new FlatBufferBuilder(128);
		CodecFixtures.encodeFlatBuffersMove(fb, raw);
		return fb.dataBuffer();
	}

	@Benchmark
	public byte[] buildEncodeFlatBuffersExactArray() {
		var fb = new FlatBufferBuilder(128);
		CodecFixtures.encodeFlatBuffersMove(fb, raw);
		return fb.sizedByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersReused() {
		reusableFbBuilder.clear();
		CodecFixtures.encodeFlatBuffersMove(reusableFbBuilder, raw);
		return reusableFbBuilder.dataBuffer();
	}

	// ---- Decode ----

	@Benchmark
	public long decodeZezeDataReadAll() {
		var d = new BMove.Data();
		d.decode(ByteBuffer.Wrap(zezeBytes));
		return CodecFixtures.checksumMove(d);
	}

	@Benchmark
	public long decodeZezeBeanReadAll() {
		var b = new BMove();
		b.decode(ByteBuffer.Wrap(zezeBytes));
		return CodecFixtures.checksumMove(b);
	}

	@Benchmark
	public long decodeProtobufReadAll() throws IOException {
		var m = codecbench.proto.Move.parseFrom(protoBytes);
		return CodecFixtures.checksumMove(m);
	}

	@Benchmark
	public long decodeFlatBuffersReadOneField() {
		return codecbench.fb.Move.getRootAsMove(fbReadBuf).roleId();
	}

	@Benchmark
	public long decodeFlatBuffersReadAllFields() {
		return CodecFixtures.checksumMove(codecbench.fb.Move.getRootAsMove(fbReadBuf));
	}

	@Benchmark
	public CodecFixtures.RawMove decodeFlatBuffersMaterialize() {
		return CodecFixtures.materializeFlatBuffersMove(codecbench.fb.Move.getRootAsMove(fbReadBuf));
	}
}

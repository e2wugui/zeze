package Benchmark.codec;

import Zeze.Serialize.ByteBuffer;
import codecbench.zeze.BPlayerData;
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

/** 场景三：多层嵌套业务 Bean（PlayerData 背包/技能/装备）跨框架编解码基准。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class PlayerDataCodecBench {
	@Param({"SMALL", "MEDIUM", "LARGE"})
	public String scale;

	private CodecFixtures.RawPlayerData raw;
	private BPlayerData zezeBean;
	private BPlayerData.Data zezeData;
	private codecbench.proto.PlayerData protoMsg;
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
		raw = CodecFixtures.createPlayerData(CodecFixtures.PlayerScale.valueOf(scale));
		expectedChecksum = CodecFixtures.checksumPlayerData(raw);

		zezeBean = CodecFixtures.buildZezePlayerBean(raw);
		zezeData = CodecFixtures.buildZezePlayerData(raw);
		zezeBean.preAllocSize(16);
		zezeData.preAllocSize(16);

		var bb = ByteBuffer.encode(zezeData);
		zezeExactSize = bb.WriteIndex;
		zezeBytes = bb.Copy();

		protoMsg = CodecFixtures.buildProtoPlayerData(raw);
		protoBytes = protoMsg.toByteArray();

		reusableZezeBuf = ByteBuffer.Allocate(zezeExactSize + 64);
		reusableProtoBytes = new byte[protoBytes.length + 64];
		reusableFbBuilder = new FlatBufferBuilder(Math.max(1024, zezeExactSize * 2));

		CodecFixtures.encodeFlatBuffersPlayerData(reusableFbBuilder, raw);
		fbReadBuf = java.nio.ByteBuffer.wrap(reusableFbBuilder.sizedByteArray());

		// 校验往返一致性
		if (ZezeExactSize.exactSize(zezeData) != zezeExactSize)
			throw new IllegalStateException("PlayerData(" + scale + ") ZezeExactSize mismatch");
		if (decodeZezeDataReadAll() != expectedChecksum)
			throw new IllegalStateException("PlayerData(" + scale + ") Zeze Data checksum mismatch");
		if (decodeZezeBeanReadAll() != expectedChecksum)
			throw new IllegalStateException("PlayerData(" + scale + ") Zeze Bean checksum mismatch");
		if (decodeProtobufReadAll() != expectedChecksum)
			throw new IllegalStateException("PlayerData(" + scale + ") Protobuf checksum mismatch");
		if (decodeFlatBuffersReadAllFields() != expectedChecksum)
			throw new IllegalStateException("PlayerData(" + scale + ") FlatBuffers readAll checksum mismatch");
		if (CodecFixtures.checksumPlayerData(decodeFlatBuffersMaterialize()) != expectedChecksum)
			throw new IllegalStateException("PlayerData(" + scale + ") FlatBuffers materialize checksum mismatch");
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
		return ByteBuffer.encode(CodecFixtures.buildZezePlayerData(raw));
	}

	@Benchmark
	public ByteBuffer buildEncodeZezeBean() {
		return ByteBuffer.encode(CodecFixtures.buildZezePlayerBean(raw));
	}

	@Benchmark
	public byte[] buildEncodeProtobuf() {
		return CodecFixtures.buildProtoPlayerData(raw).toByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersOwned() {
		var fb = new FlatBufferBuilder(1024);
		CodecFixtures.encodeFlatBuffersPlayerData(fb, raw);
		return fb.dataBuffer();
	}

	@Benchmark
	public byte[] buildEncodeFlatBuffersExactArray() {
		var fb = new FlatBufferBuilder(1024);
		CodecFixtures.encodeFlatBuffersPlayerData(fb, raw);
		return fb.sizedByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersReused() {
		reusableFbBuilder.clear();
		CodecFixtures.encodeFlatBuffersPlayerData(reusableFbBuilder, raw);
		return reusableFbBuilder.dataBuffer();
	}

	// ---- Decode ----

	@Benchmark
	public long decodeZezeDataReadAll() {
		var d = new BPlayerData.Data();
		d.decode(ByteBuffer.Wrap(zezeBytes));
		return CodecFixtures.checksumPlayerData(d);
	}

	@Benchmark
	public long decodeZezeBeanReadAll() {
		var b = new BPlayerData();
		b.decode(ByteBuffer.Wrap(zezeBytes));
		return CodecFixtures.checksumPlayerData(b);
	}

	@Benchmark
	public long decodeProtobufReadAll() throws IOException {
		var m = codecbench.proto.PlayerData.parseFrom(protoBytes);
		return CodecFixtures.checksumPlayerData(m);
	}

	@Benchmark
	public long decodeFlatBuffersReadOneField() {
		return codecbench.fb.PlayerData.getRootAsPlayerData(fbReadBuf).roleId();
	}

	@Benchmark
	public long decodeFlatBuffersReadAllFields() {
		return CodecFixtures.checksumPlayerData(codecbench.fb.PlayerData.getRootAsPlayerData(fbReadBuf));
	}

	@Benchmark
	public CodecFixtures.RawPlayerData decodeFlatBuffersMaterialize() {
		return CodecFixtures.materializeFlatBuffersPlayerData(codecbench.fb.PlayerData.getRootAsPlayerData(fbReadBuf));
	}
}

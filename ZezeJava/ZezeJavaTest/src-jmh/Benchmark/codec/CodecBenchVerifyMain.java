package Benchmark.codec;

import Zeze.Arch.Beans.BSend;
import Zeze.Serialize.ByteBuffer;
import codecbench.zeze.BMove;
import codecbench.zeze.BPlayerData;
import com.google.flatbuffers.FlatBufferBuilder;
import com.google.protobuf.RuntimeVersion;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 校验跨框架序列化基准：
 * 1. Protobuf RuntimeVersion == 4.30.2 且类路径仅存在单个 protobuf-java jar。
 * 2. FlatBuffers schema ValidateVersion 通过（25.2.10）。
 * 3. ZezeExactSize 精确等于实际 ByteBuffer.WriteIndex。
 * 4. Zeze Bean 与 Zeze Data 逐字节一致。
 * 5. Zeze / Protobuf / FlatBuffers(直读与物化) 往返校验和一致。
 * 6. 输出 wire size 对比表及 codec-wire-sizes.json（含 SendMixed 各分布的平均 wire size）。
 */
public final class CodecBenchVerifyMain {
	private static final String EXPECTED_PROTOBUF_VERSION = "4.30.2";

	private CodecBenchVerifyMain() {
	}

	public static void main(String[] args) throws Exception {
		verifyDependencies();

		Map<String, double[]> wireSizes = new LinkedHashMap<>();

		// 1. Move
		verifyMove(wireSizes);

		// 2. Send (fixed sizes)
		for (int size : CodecFixtures.SEND_SIZES)
			verifySend(size, wireSizes);

		// 3. SendMixed (mean wire sizes for allocation amplification)
		recordMixedWireSizes(wireSizes);

		// 4. PlayerData
		for (CodecFixtures.PlayerScale scale : CodecFixtures.PlayerScale.values())
			verifyPlayerData(scale, wireSizes);

		// Print table
		System.out.println();
		System.out.printf("%-34s %12s %12s %12s%n", "Scenario", "Zeze (B)", "Protobuf (B)", "FlatBuf (B)");
		System.out.println("-".repeat(74));
		for (var e : wireSizes.entrySet()) {
			double[] v = e.getValue();
			System.out.printf("%-34s %12s %12s %12s%n", e.getKey(), fmt(v[0]), fmt(v[1]), fmt(v[2]));
		}

		// Write JSON
		Path outPath = Path.of(args.length > 0 ? args[0] : "codec-wire-sizes.json");
		if (outPath.getParent() != null)
			Files.createDirectories(outPath.getParent());
		var sb = new StringBuilder("{\n");
		int idx = 0;
		for (var e : wireSizes.entrySet()) {
			double[] v = e.getValue();
			sb.append("  \"").append(e.getKey()).append("\": {")
					.append("\"zeze\": ").append(jsonNum(v[0])).append(", ")
					.append("\"protobuf\": ").append(jsonNum(v[1])).append(", ")
					.append("\"flatbuffers\": ").append(jsonNum(v[2]))
					.append("}");
			if (++idx < wireSizes.size())
				sb.append(',');
			sb.append('\n');
		}
		sb.append("}\n");
		Files.writeString(outPath, sb.toString(), StandardCharsets.UTF_8);
		System.out.println("\nWrote wire sizes to: " + outPath.toAbsolutePath());
		System.out.println("ALL CODEC BENCH VERIFICATIONS PASSED.");
	}

	private static void verifyDependencies() {
		String pbVer = RuntimeVersion.MAJOR + "." + RuntimeVersion.MINOR + "." + RuntimeVersion.PATCH;
		if (!EXPECTED_PROTOBUF_VERSION.equals(pbVer)) {
			throw new IllegalStateException("Unexpected protobuf-java runtime version: " + pbVer
					+ ", expected " + EXPECTED_PROTOBUF_VERSION);
		}
		String cp = System.getProperty("java.class.path", "");
		long pbJarCount = Arrays.stream(cp.split(java.util.regex.Pattern.quote(File.pathSeparator)))
				.map(p -> new File(p).getName())
				.filter(name -> name.startsWith("protobuf-java-") && name.endsWith(".jar"))
				.count();
		if (pbJarCount != 1) {
			throw new IllegalStateException("Expected exactly 1 protobuf-java jar on JMH classpath, found " + pbJarCount);
		}
		codecbench.fb.Move.ValidateVersion();
		codecbench.fb.Send.ValidateVersion();
		codecbench.fb.PlayerData.ValidateVersion();
		System.out.println("Dependencies OK: protobuf-java=" + pbVer + " (single jar), flatbuffers=25.2.10 (ValidateVersion passed)");
	}

	private static void verifyMove(Map<String, double[]> wireSizes) throws Exception {
		var raw = CodecFixtures.defaultMove();
		long expected = CodecFixtures.checksumMove(raw);

		var zezeBean = CodecFixtures.buildZezeMoveBean(raw);
		var zezeData = CodecFixtures.buildZezeMoveData(raw);
		int calcBean = ZezeExactSize.exactSize(zezeBean);
		int calcData = ZezeExactSize.exactSize(zezeData);
		var bbBean = ByteBuffer.encode(zezeBean);
		var bbData = ByteBuffer.encode(zezeData);
		assertEq("Move exactSize(bean)", calcBean, bbBean.WriteIndex);
		assertEq("Move exactSize(data)", calcData, bbData.WriteIndex);
		if (!Arrays.equals(bbBean.Copy(), bbData.Copy()))
			throw new IllegalStateException("Move: Zeze Bean and Data wire bytes differ!");

		var decodedBean = new BMove();
		decodedBean.decode(ByteBuffer.Wrap(bbBean.Bytes, 0, bbBean.WriteIndex));
		assertEq("Move Zeze Bean checksum", expected, CodecFixtures.checksumMove(decodedBean));

		var decodedData = new BMove.Data();
		decodedData.decode(ByteBuffer.Wrap(bbData.Bytes, 0, bbData.WriteIndex));
		assertEq("Move Zeze Data checksum", expected, CodecFixtures.checksumMove(decodedData));

		var proto = CodecFixtures.buildProtoMove(raw);
		byte[] protoBytes = proto.toByteArray();
		var decodedProto = codecbench.proto.Move.parseFrom(protoBytes);
		assertEq("Move Protobuf checksum", expected, CodecFixtures.checksumMove(decodedProto));

		var fb = new FlatBufferBuilder(128);
		CodecFixtures.encodeFlatBuffersMove(fb, raw);
		byte[] fbBytes = fb.sizedByteArray();
		var fbRoot = codecbench.fb.Move.getRootAsMove(java.nio.ByteBuffer.wrap(fbBytes));
		assertEq("Move FlatBuffers readAll checksum", expected, CodecFixtures.checksumMove(fbRoot));
		assertEq("Move FlatBuffers materialize checksum", expected,
				CodecFixtures.checksumMove(CodecFixtures.materializeFlatBuffersMove(fbRoot)));

		wireSizes.put("Move", new double[]{bbData.WriteIndex, protoBytes.length, fbBytes.length});
	}

	private static void verifySend(int size, Map<String, double[]> wireSizes) throws Exception {
		var raw = CodecFixtures.createSend(size, 1);
		long expected = CodecFixtures.checksumSend(raw);

		var zeze = CodecFixtures.buildZezeSend(raw);
		int calc = ZezeExactSize.exactSize(zeze);
		var bb = ByteBuffer.encode(zeze);
		assertEq("Send(" + size + ") exactSize", calc, bb.WriteIndex);

		var decodedZeze = new BSend();
		decodedZeze.decode(ByteBuffer.Wrap(bb.Bytes, 0, bb.WriteIndex));
		assertEq("Send(" + size + ") Zeze checksum", expected, CodecFixtures.checksumSend(decodedZeze));

		var proto = CodecFixtures.buildProtoSend(raw);
		byte[] protoBytes = proto.toByteArray();
		var decodedProto = codecbench.proto.Send.parseFrom(protoBytes);
		assertEq("Send(" + size + ") Protobuf checksum", expected, CodecFixtures.checksumSend(decodedProto));

		var fb = new FlatBufferBuilder(size + 64);
		CodecFixtures.encodeFlatBuffersSend(fb, raw);
		byte[] fbBytes = fb.sizedByteArray();
		var fbRoot = codecbench.fb.Send.getRootAsSend(java.nio.ByteBuffer.wrap(fbBytes));
		assertEq("Send(" + size + ") FlatBuffers readAll checksum", expected, CodecFixtures.checksumSend(fbRoot));
		assertEq("Send(" + size + ") FlatBuffers materialize checksum", expected,
				CodecFixtures.checksumSend(CodecFixtures.materializeFlatBuffersSend(fbRoot)));

		wireSizes.put("Send:" + size, new double[]{bb.WriteIndex, protoBytes.length, fbBytes.length});
	}

	private static void recordMixedWireSizes(Map<String, double[]> wireSizes) {
		double[] s100 = wireSizes.get("Send:100");
		double[] s64k = wireSizes.get("Send:65536");
		double[] s128k = wireSizes.get("Send:131072");
		wireSizes.put("SendMixed:FIXED_100B", s100.clone());
		wireSizes.put("SendMixed:FIXED_128KB", s128k.clone());
		wireSizes.put("SendMixed:OCCASIONAL_64KB_1_IN_1000", avg(s100, 999, s64k, 1));
		wireSizes.put("SendMixed:PERIODIC_64KB_1_IN_10", avg(s100, 9, s64k, 1));
		wireSizes.put("SendMixed:ALTERNATING_100B_64KB", avg(s100, 1, s64k, 1));
		wireSizes.put("SendMixed:BURST_THEN_100B", s100.clone());
	}

	private static double[] avg(double[] a, int wa, double[] b, int wb) {
		double total = wa + wb;
		return new double[]{
				(a[0] * wa + b[0] * wb) / total,
				(a[1] * wa + b[1] * wb) / total,
				(a[2] * wa + b[2] * wb) / total
		};
	}

	private static void verifyPlayerData(CodecFixtures.PlayerScale scale, Map<String, double[]> wireSizes) throws Exception {
		var raw = CodecFixtures.createPlayerData(scale);
		long expected = CodecFixtures.checksumPlayerData(raw);

		var zezeBean = CodecFixtures.buildZezePlayerBean(raw);
		var zezeData = CodecFixtures.buildZezePlayerData(raw);
		int calcBean = ZezeExactSize.exactSize(zezeBean);
		int calcData = ZezeExactSize.exactSize(zezeData);
		var bbBean = ByteBuffer.encode(zezeBean);
		var bbData = ByteBuffer.encode(zezeData);
		assertEq("PlayerData(" + scale + ") exactSize(bean)", calcBean, bbBean.WriteIndex);
		assertEq("PlayerData(" + scale + ") exactSize(data)", calcData, bbData.WriteIndex);
		if (!Arrays.equals(bbBean.Copy(), bbData.Copy()))
			throw new IllegalStateException("PlayerData(" + scale + "): Zeze Bean and Data wire bytes differ!");

		var decodedBean = new BPlayerData();
		decodedBean.decode(ByteBuffer.Wrap(bbBean.Bytes, 0, bbBean.WriteIndex));
		assertEq("PlayerData(" + scale + ") Zeze Bean checksum", expected, CodecFixtures.checksumPlayerData(decodedBean));

		var decodedData = new BPlayerData.Data();
		decodedData.decode(ByteBuffer.Wrap(bbData.Bytes, 0, bbData.WriteIndex));
		assertEq("PlayerData(" + scale + ") Zeze Data checksum", expected, CodecFixtures.checksumPlayerData(decodedData));

		var proto = CodecFixtures.buildProtoPlayerData(raw);
		byte[] protoBytes = proto.toByteArray();
		var decodedProto = codecbench.proto.PlayerData.parseFrom(protoBytes);
		assertEq("PlayerData(" + scale + ") Protobuf checksum", expected, CodecFixtures.checksumPlayerData(decodedProto));

		var fb = new FlatBufferBuilder(1024);
		CodecFixtures.encodeFlatBuffersPlayerData(fb, raw);
		byte[] fbBytes = fb.sizedByteArray();
		var fbRoot = codecbench.fb.PlayerData.getRootAsPlayerData(java.nio.ByteBuffer.wrap(fbBytes));
		assertEq("PlayerData(" + scale + ") FlatBuffers readAll checksum", expected, CodecFixtures.checksumPlayerData(fbRoot));
		assertEq("PlayerData(" + scale + ") FlatBuffers materialize checksum", expected,
				CodecFixtures.checksumPlayerData(CodecFixtures.materializeFlatBuffersPlayerData(fbRoot)));

		wireSizes.put("PlayerData:" + scale.name(), new double[]{bbData.WriteIndex, protoBytes.length, fbBytes.length});
	}

	private static void assertEq(String label, long expected, long actual) {
		if (expected != actual)
			throw new IllegalStateException(label + " mismatch: expected=" + expected + ", actual=" + actual);
	}

	private static String fmt(double v) {
		return v == Math.rint(v) ? String.format("%.0f", v) : String.format("%.2f", v);
	}

	private static String jsonNum(double v) {
		return v == Math.rint(v) ? String.format("%.0f", v) : String.format("%.4f", v);
	}
}

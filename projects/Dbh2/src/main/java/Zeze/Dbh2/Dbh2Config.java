package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import Zeze.Config;
import Zeze.Util.KVNotNull;
import org.w3c.dom.Element;

/**
 * Dbh2 配置项：RPC 超时、多 CommitServer 端点列表、分桶阈值与迁移超时。
 */
public class Dbh2Config implements Config.ICustomize {
	// 桶侧悬挂事务裁决超时相对 prepareMaxTime 的最小安全余量
	public static final long MinBucketUndoMarginMs = 60_000;

	private int rpcTimeout = 60_000;
	private long prepareMaxTime = 80_000;
	private long bucketMaxTime = 140_000;
	private int splitPutCount = 100;
	private double splitLoad = 5000 * 0.8;
	private double splitMaxManagerLoad = splitLoad * 4;
	private int raftClusterCount = 3;
	// Master 连续未收到有效导入进展的中止时限；源桶据此调整上报间隔，建议两端配置一致。
	private long migrationTimeoutMs = 600_000;
	// 2PC 提交点默认使用普通写。需要在确认提交前同步刷盘时，在 CommitServer 上开启 CommitSyncWrite。
	private boolean commitSyncWrite = false;
	// CommitServer 显式持久化目录（非空时优先于系统属性 Dbh2CommitRocksHome + instanceId，彻底解耦业务 ServerId）
	private String commitRocksHome = "";
	// 客户端连接单个 CommitServer 的建连超时上限（独立于 210s 级 Commit RPC 超时，便于快速发包前 failover）
	private int commitConnectTimeoutMs = 3_000;
	// 多实例 CommitServer 端点列表（CommitServerAddress="host1:port1,host2:port2,..."）
	private final ArrayList<KVNotNull<String, Integer>> commitServers = new ArrayList<>();

	public boolean isCommitSyncWrite() {
		return commitSyncWrite;
	}

	public void setCommitSyncWrite(boolean value) {
		commitSyncWrite = value;
	}

	public String getCommitRocksHome() {
		return commitRocksHome;
	}

	public void setCommitRocksHome(String value) {
		commitRocksHome = value != null ? value.trim() : "";
	}

	public int getCommitConnectTimeoutMs() {
		return commitConnectTimeoutMs;
	}

	public void setCommitConnectTimeoutMs(int value) {
		commitConnectTimeoutMs = Math.max(500, value);
	}

	public List<KVNotNull<String, Integer>> getCommitServers() {
		return Collections.unmodifiableList(commitServers);
	}

	public void setCommitServers(List<KVNotNull<String, Integer>> servers) {
		// 入参可能是 getCommitServers() 返回的只读视图或其子列表。
		var snapshot = List.copyOf(servers);
		commitServers.clear();
		commitServers.addAll(snapshot);
	}

	public int getRpcTimeout() {
		return rpcTimeout;
	}

	public void setRpcTimeout(int value) {
		validateCommitTimeout(value, prepareMaxTime);
		rpcTimeout = value;
	}

	public int getRaftClusterCount() {
		return raftClusterCount;
	}

	public double getSplitMaxManagerLoad() {
		return splitMaxManagerLoad;
	}

	public double getSplitLoad() {
		return splitLoad;
	}

	public int getSplitPutCount() {
		return splitPutCount;
	}

	public long getPrepareMaxTime() {
		return prepareMaxTime;
	}

	// 远程 Commit RPC 等待上界：覆盖服务端同步 decide + deliver 全流程及往返余量
	public long getCommitRpcTimeout() {
		return prepareMaxTime + commitOverhead(rpcTimeout);
	}

	private static long commitOverhead(int rpc) {
		return 2L * rpc + Dbh2Agent.SendForWaitGraceMs + 5_000L;
	}

	private static void validateCommitTimeout(int rpc, long prepare) {
		// 先比较再相加，避免极大 PrepareMaxTime 使 long 本身溢出。
		if (rpc <= 0 || prepare <= 0 || prepare > Integer.MAX_VALUE - commitOverhead(rpc))
			throw new IllegalArgumentException("Invalid Commit RPC timeout: RpcTimeout=" + rpc
					+ " PrepareMaxTime=" + prepare);
	}

	public long getBucketMaxTime() {
		return bucketMaxTime;
	}

	public long getMigrationTimeoutMs() {
		return migrationTimeoutMs;
	}

	public void setMigrationTimeoutMs(long value) {
		migrationTimeoutMs = value;
	}

	@Override
	public String getName() {
		return "Dbh2Config";
	}

	public static List<KVNotNull<String, Integer>> parseCommitServerAddresses(String raw) {
		var result = new ArrayList<KVNotNull<String, Integer>>();
		for (var part : raw.split("[,;]")) {
			var trimmed = part.trim();
			if (trimmed.isEmpty())
				continue;
			int sep = trimmed.lastIndexOf(':');
			if (sep <= 0 || sep + 1 >= trimmed.length())
				throw new RuntimeException("Dbh2Config CommitServerAddress entry must be host:port, got: " + trimmed);
			var host = trimmed.substring(0, sep).trim();
			int port = Integer.parseInt(trimmed.substring(sep + 1).trim());
			if (host.isEmpty() || port <= 0 || port > 65535)
				throw new RuntimeException("Dbh2Config CommitServerAddress invalid host:port, got: " + trimmed);
			result.add(KVNotNull.create(host, port));
		}
		return result;
	}

	@Override
	public void parse(Element self) {
		var attr = self.getAttribute("RpcTimeout");
		if (!attr.isBlank())
			rpcTimeout = Integer.parseInt(attr);

		attr = self.getAttribute("PrepareMaxTime");
		if (!attr.isBlank())
			prepareMaxTime = Long.parseLong(attr);

		if (prepareMaxTime > 0)
			prepareMaxTime = Math.max(prepareMaxTime, rpcTimeout + 1_000L);
		validateCommitTimeout(rpcTimeout, prepareMaxTime);

		attr = self.getAttribute("BucketMaxTime");
		if (!attr.isBlank())
			bucketMaxTime = Long.parseLong(attr);

		if (bucketMaxTime - prepareMaxTime < MinBucketUndoMarginMs)
			throw new RuntimeException("Dbh2Config BucketMaxTime must be >= PrepareMaxTime + "
					+ MinBucketUndoMarginMs + ", got: RpcTimeout=" + rpcTimeout
					+ " PrepareMaxTime=" + prepareMaxTime + " BucketMaxTime=" + bucketMaxTime);

		attr = self.getAttribute("SplitPutCount");
		if (!attr.isBlank())
			splitPutCount = Integer.parseInt(attr);

		attr = self.getAttribute("SplitLoad");
		if (!attr.isBlank())
			splitLoad = Double.parseDouble(attr);

		attr = self.getAttribute("SplitMaxManagerLoad");
		if (!attr.isBlank())
			splitMaxManagerLoad = Double.parseDouble(attr);

		attr = self.getAttribute("RaftClusterCount");
		if (!attr.isBlank())
			raftClusterCount = Integer.parseInt(attr);

		attr = self.getAttribute("MigrationTimeoutMs");
		if (!attr.isBlank())
			migrationTimeoutMs = Long.parseLong(attr);

		attr = self.getAttribute("CommitSyncWrite").strip();
		if (!attr.isEmpty()) {
			if (!"true".equalsIgnoreCase(attr) && !"false".equalsIgnoreCase(attr))
				throw new IllegalArgumentException("CommitSyncWrite must be true or false, got: " + attr);
			commitSyncWrite = Boolean.parseBoolean(attr);
		}

		attr = self.getAttribute("CommitRocksHome");
		if (!attr.isBlank())
			commitRocksHome = attr.trim();

		attr = self.getAttribute("CommitConnectTimeoutMs");
		if (!attr.isBlank())
			commitConnectTimeoutMs = Math.max(500, Integer.parseInt(attr));

		attr = self.getAttribute("CommitServerAddress");
		if (!attr.isBlank()) {
			var parsed = parseCommitServerAddresses(attr);
			if (parsed.isEmpty())
				throw new RuntimeException("Dbh2Config CommitServerAddress has no valid endpoints: " + attr);
			commitServers.clear();
			commitServers.addAll(parsed);
		}
	}
}

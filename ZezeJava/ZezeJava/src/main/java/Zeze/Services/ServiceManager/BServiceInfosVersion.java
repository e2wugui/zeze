package Zeze.Services.ServiceManager;

import java.util.HashMap;
import java.util.ArrayList;
import Zeze.Builtin.ServiceManagerWithRaft.BServerState;
import Zeze.Builtin.ServiceManagerWithRaft.BServiceInfosVersionRocks;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Services.ServiceManagerServer;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/**
 * 按版本分桶的服务地址集合：version→BServiceInfos，version=0通常表示全部版本。
 */
public class BServiceInfosVersion implements Serializable {
	private final LongHashMap<BServiceInfos> infosVersion = new LongHashMap<>(); // key:version

	public BServiceInfosVersion() {
	}

	/** 调用方持订阅状态锁：复制版本桶及桶内列表，使一次导出的多次读取使用同一份地址集合。 */
	public BServiceInfosVersion(BServiceInfosVersion other) {
		for (var it = other.infosVersion.iterator(); it.moveToNext(); ) {
			var infos = new BServiceInfos();
			infos.getSortedIdentities().addAll(it.value().getSortedIdentities());
			infosVersion.put(it.key(), infos);
		}
	}

	public BServiceInfosVersion(IByteBuffer bb) {
		decode(bb);
	}

	public BServiceInfosVersion(long hopeVersion, ServiceManagerServer.ServiceState state) {
		if (hopeVersion != 0) {
			var identityMap = state.getServiceInfos().get(hopeVersion);
			if (identityMap != null)
				copyAndSortIdentityMap(hopeVersion, identityMap);
		} else {
			for (var e : state.getServiceInfos().entrySet())
				copyAndSortIdentityMap(e.getKey(), e.getValue());
		}
	}

	public BServiceInfosVersion(long hopeVersion, BServerState state) {
		if (hopeVersion != 0) {
			var identityMap = state.getServiceInfosVersion().get(hopeVersion);
			if (identityMap != null)
				copyAndSortIdentityMap(hopeVersion, identityMap);
		} else {
			for (var e : state.getServiceInfosVersion().entrySet())
				copyAndSortIdentityMap(e.getKey(), e.getValue());
		}
	}

	private void copyAndSortIdentityMap(long version, HashMap<String, BServiceInfo> identityMap) {
		if (!identityMap.isEmpty()) {
			var infos = new BServiceInfos();
			infos.getSortedIdentities().addAll(identityMap.values());
			infos.getSortedIdentities().sort(BServiceInfos.comparer);
			infosVersion.put(version, infos);
		}
	}

	private void copyAndSortIdentityMap(long version, BServiceInfosVersionRocks identityMap) {
		if (identityMap.getServiceInfos().size() > 0) {
			var infos = new BServiceInfos();
			for (var info : identityMap.getServiceInfos().values()) {
				infos.getSortedIdentities().add(new BServiceInfo(info.getServiceName(), info.getServiceIdentity(),
						info.getVersion(), info.getPassiveIp(), info.getPassivePort(), info.getExtraInfo()));
			}
			infos.getSortedIdentities().sort(BServiceInfos.comparer);
			infosVersion.put(version, infos);
		}
	}

	// 按需扫描而非缓存，以反映增量变更；调用方需持锁保证与修改互斥。
	private @Nullable BServiceInfos findNewestInfos() {
		BServiceInfos resultInfos = null;
		var maxVersion = Long.MIN_VALUE;
		for (var it = infosVersion.iterator(); it.moveToNext(); ) {
			// 跳过空桶，避免最新版本指向空列表。
			if (!it.value().getSortedIdentities().isEmpty() && maxVersion <= it.key()) {
				maxVersion = it.key();
				resultInfos = it.value();
			}
		}
		return resultInfos;
	}

	public @Nullable BServiceInfos getInfos(long version) {
		return infosVersion.get(version);
	}

	public BServiceInfos getOrAddInfos(long version) {
		var infos = infosVersion.computeIfAbsent(version, (key) -> new BServiceInfos());
		if (infos == null)
			throw new IllegalStateException("BServiceInfosVersion.computeIfAbsent returned null");
		return infos;
	}

	public LongHashMap<BServiceInfos>.Iterator getInfosIterator() {
		return infosVersion.iterator();
	}

	void pruneEmptyVersions() {
		var empty = new ArrayList<Long>();
		for (var it = infosVersion.iterator(); it.moveToNext(); ) {
			if (it.value().getSortedIdentities().isEmpty())
				empty.add(it.key());
		}
		for (var version : empty)
			infosVersion.remove(version); // 在遍历之后删除，避免开放寻址挪桶使迭代漏项
	}

	public @Nullable BServiceInfos getNewestInfos() {
		return findNewestInfos();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteUInt(infosVersion.size());
		for (var it = infosVersion.iterator(); it.moveToNext(); ) {
			bb.WriteLong(it.key());
			it.value().encode(bb);
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		infosVersion.clear();
		for (var i = bb.ReadUInt(); i > 0; --i) {
			var version = bb.ReadLong();
			var infos = new BServiceInfos();
			infos.decode(bb);
			if (!infos.getSortedIdentities().isEmpty())
				infosVersion.put(version, infos);
		}
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize(64);

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get();
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size);
	}

	@Override
	public String toString() {
		return "BServiceInfosVersion" + infosVersion;
	}
}

package Zeze.Services.ServiceManager;

import java.util.Collections;
import java.util.Comparator;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.FewModifyList;
import org.jspecify.annotations.Nullable;

/**
 * 同一服务的按identity排序地址列表：数字identity按数值比较（'@'/'#'前缀走字符串比较），
 * 支持二叉查找插入/删除。
 */
public final class BServiceInfos implements Serializable {
	public static final Comparator<BServiceInfo> comparer = (si1, si2) -> {
		var id1 = si1.getServiceIdentity();
		var id2 = si2.getServiceIdentity();
		// 分类必须独立于另一侧：parseLong接受Unicode数字，混合词法/数值比较会出现比较环。
		int kind1 = identityKind(id1), kind2 = identityKind(id2);
		if (kind1 != kind2)
			return Integer.compare(kind1, kind2);
		if (kind1 != 1)
			return id1.compareTo(id2);
		int cmp = Long.compare(Long.parseLong(id1), Long.parseLong(id2));
		return cmp != 0 ? cmp : id1.compareTo(id2); // 数值相同的不同字符串仍是不同注册identity。
	};

	private static int identityKind(String identity) {
		return identity.isEmpty() || identity.charAt(0) == '#' ? 0 : identity.charAt(0) == '@' ? 2 : 1;
	}

	private final FewModifyList<BServiceInfo> sortedIdentities = new FewModifyList<>(); // 按 ServiceIdentity 排序

	public FewModifyList<BServiceInfo> getSortedIdentities() {
		return sortedIdentities;
	}

	/**
	 * @return 被替换的旧 BServiceInfo，不存在时返回 null
	 */
	public @Nullable BServiceInfo insert(BServiceInfo info) {
		int index = Collections.binarySearch(sortedIdentities, info, comparer);
		if (index >= 0) {
			var exist = sortedIdentities.get(index);
			sortedIdentities.set(index, info);
			return exist;
		}
		sortedIdentities.add(~index, info);
		return null;
	}

	public @Nullable BServiceInfo remove(BServiceInfo info) {
		int index = Collections.binarySearch(sortedIdentities, info, comparer);
		return index >= 0 ? sortedIdentities.remove(index) : null;
	}

	public @Nullable BServiceInfo findServiceInfo(BServiceInfo info) {
		var snapshot = sortedIdentities.snapshot();
		int index = Collections.binarySearch(snapshot, info, comparer);
		return index >= 0 ? snapshot.get(index) : null;
	}

	public @Nullable BServiceInfo findServiceInfoByIdentity(String identity) {
		return findServiceInfo(new BServiceInfo("", identity, 0)); // 比较时只看identity
	}

	public @Nullable BServiceInfo findServiceInfoByServerId(int serverId) {
		return findServiceInfoByIdentity(String.valueOf(serverId));
	}

	@Override
	public void decode(IByteBuffer bb) {
		sortedIdentities.clear();
		for (int c = bb.ReadUInt(); c > 0; --c)
			sortedIdentities.add(new BServiceInfo(bb));
		// 旧服务端的身份排序可能不同，后续增量和查找使用本地比较器。
		sortedIdentities.sort(comparer);
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteUInt(sortedIdentities.size());
		for (var service : sortedIdentities) {
			service.encode(bb);
		}
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize(32);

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
		return "BServiceInfos" + sortedIdentities;
	}
}

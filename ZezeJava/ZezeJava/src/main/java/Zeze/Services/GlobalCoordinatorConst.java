package Zeze.Services;

import java.io.IOException;
import Zeze.Net.Binary;

/**
 * 全局缓存管理器协议共用的锁状态码与Acquire/Reduce/Cleanup错误码常量。
 */
public interface GlobalCoordinatorConst {
	IOException kickException = new IOException("GlobalCoordinator kick");

	int StateInvalid = 0;
	int StateShare = 1;
	int StateModify = 2;
	int StateRemoving = 3;

	int StateRemoved = 10; // 从容器(Cache或Global)中删除后设置的状态，最后一个状态。
	int StateReduceRpcTimeout = 11; // 用来表示 reduce 超时失败。不是状态。
	int StateReduceException = 12; // 用来表示 reduce 异常失败。不是状态。
	int StateReduceNetError = 13; // 用来表示 reduce 网络失败。不是状态。
	int StateReduceDuplicate = 14; // 用来表示重复的 reduce。错误报告，不是状态。
	int StateReduceSessionNotFound = 15;
	int StateReduceErrorFreshAcquire = 16; // 错误码，too many try 处理机制

	int AcquireShareDeadLockFound = 21;
	int AcquireShareAlreadyIsModify = 22;
	int AcquireModifyDeadLockFound = 23;
	int AcquireErrorState = 24;
	int AcquireModifyAlreadyIsModify = 25;
	int AcquireShareFailed = 26;
	int AcquireModifyFailed = 27;
	int AcquireException = 28;
	int AcquireInvalidFailed = 29;
	int AcquireNotLogin = 30;
	int AcquireFreshSource = 31;
	/** Acquire/Reclaim 目标全局键不属于当前分片（hash(gkey) % shardCount != shardIndex）。 */
	int AcquireWrongShard = 32;
	/** Acquire 目标全局键长度超过当前协议包上限所能经 Reclaim 重报的单键最大字节数。 */
	int AcquireKeyTooLarge = 33;

	int ReduceErrorState = 41;
	int ReduceShareAlreadyIsInvalid = 42;
	int ReduceShareAlreadyIsShare = 43;
	int ReduceInvalidAlreadyIsInvalid = 44;

	/** 只有成功及明确的幂等确认码允许使用Reduce的结果状态；错误应答可能只有默认结果。 */
	static boolean isReduceResultCodeSuccess(long resultCode) {
		return resultCode == 0 || resultCode == ReduceShareAlreadyIsInvalid
				|| resultCode == ReduceShareAlreadyIsShare || resultCode == ReduceInvalidAlreadyIsInvalid;
	}

	int CleanupErrorSecureKey = 60;
	int CleanupErrorGlobalCoordinatorHashIndex = 61;
	int CleanupErrorHasConnection = 62;
	int CleanupErrorDisabled = 63;

	int ReLoginBindSocketFail = 80;
	/** 永久会话撤销：当前有效/待握手连接收到后 GS 必须立即 halt。 */
	int SessionRevoked = 81;
	/** 代次或任期不匹配：永久失效，GS 立即 halt。 */
	int EpochMismatch = 82;
	/** 临时连接绑定冲突：旧连接尚未清理完，租期内可重试。 */
	int BindConflict = 83;
	/** 热备 GlobalCoordinator 正在执行 Modify-Only RECLAIM 锁表重建：新 Login/Acquire 暂缓重试。 */
	int GlobalReclaiming = 84;
	/** 当前 GlobalCoordinator 节点任期已被新主抢占。 */
	int GlobalNotLeader = 85;
	/** 客户端与服务端的分片编号或分片总数不匹配（永久配置错误）。 */
	int ShardMismatch = 86;

	static int computeShardIndex(Binary gkey, int shardCount) {
		return shardCount <= 1 ? 0 : Integer.remainderUnsigned(gkey.hashCode(), shardCount);
	}

	static boolean isKeyOwnedByShard(Binary gkey, int shardIndex, int shardCount) {
		return computeShardIndex(gkey, shardCount) == shardIndex;
	}

	/**
	 * 校验 Login/ReLogin 携带的分片编号与分片总数：
	 * reqShardCount == 0 仅在单分片部署下兼容未显式填 shardCount 的直发客户端；
	 * 多分片部署或客户端显式传入 >0 时，必须与服务端 shardCount 精确一致。
	 */
	static boolean isLoginShardValid(int reqShardIndex, int reqShardCount, int actualShardIndex, int actualShardCount) {
		if (reqShardIndex != actualShardIndex)
			return false;
		return reqShardCount == actualShardCount || (reqShardCount == 0 && actualShardCount == 1);
	}

	int NormalCloseUnbindFail = 100;

	int LoginBindSocketFail = 120;
}

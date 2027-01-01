package Zeze;

import Zeze.Net.Protocol;

/**
 * 模块接口：名字/编号、生命周期与错误码编码。
 */
public interface IModule {
	/** 模块全名（含命名空间前缀，如 {@code Solution.Module}），在同一应用内唯一。 */
	String getFullName();

	/** 模块短名（不含命名空间前缀）。 */
	String getName();

	/** 模块唯一编号，用于协议类型 ID 与模块错误码编码。 */
	int getId();

	/** 所有模块构造完成后注册协议、表等实例内声明。 */
	default void Register() {
	}

	/** 所有模块注册完成后初始化跨模块依赖，不获取运行资源。 */
	default void Initialize() throws Exception {
	}

	/** Zeze 运行时就绪后启动模块、获取运行资源。 */
	default void Start() throws Exception {
	}

	/** 由应用在服务就绪后调用。 */
	default void StartLast() throws Exception {
	}

	/** 与 StartLast 配对，允许多应用协调时提前通知。StartLast 部分启动失败时也会调用。 */
	default void StopBefore() throws Exception {
	}

	/** 停止模块并释放运行资源。Start 中途失败时也会调用。 */
	default void Stop() throws Exception {
	}

	/** 显式反注册。已开表须等 Application.stop() 完成后再反注册。 */
	default void UnRegister() {
	}

	/** 将当前模块编号与模块内错误码编码为 64 位结果码（高 32 位为模块编号，低 32 位为错误码）。 */
	default long errorCode(int code) {
		return errorCode(getId(), code);
	}

	/** 将指定模块编号与模块内错误码编码为 64 位结果码（高 32 位为模块编号，低 32 位为错误码）。 */
	static long errorCode(int moduleId, int code) {
		return Protocol.makeTypeId(moduleId, code);
	}

	/** 从编码后的 64 位结果码中提取高 32 位模块编号。 */
	static int getModuleId(long result) {
		return Protocol.getModuleId(result);
	}

	/** 从编码后的 64 位结果码中提取低 32 位模块内错误码。 */
	static int getErrorCode(long result) {
		return Protocol.getProtocolId(result);
	}
}

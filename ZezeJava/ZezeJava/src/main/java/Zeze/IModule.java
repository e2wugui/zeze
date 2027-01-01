package Zeze;

import Zeze.Net.Protocol;

/**
 * 模块接口：名字/编号、生命周期与错误码编码。
 */
public interface IModule {
	String getFullName();

	String getName();

	int getId();

	/** 所有模块构造完成后注册协议、表等实例内声明。 */
	default void Register() {
	}

	/** 所有模块注册完成后初始化跨模块依赖，不获取运行资源。 */
	default void Initialize() throws Exception {
	}

	default void Start() throws Exception {
	}

	/** 由应用在服务就绪后调用。 */
	default void StartLast() throws Exception {
	}

	/** 与 StartLast 配对，允许多应用协调时提前通知。StartLast 部分启动失败时也会调用。 */
	default void StopBefore() throws Exception {
	}

	/** Start 中途失败时也会调用。 */
	default void Stop() throws Exception {
	}

	/** 显式反注册。已开表须等 Application.stop() 完成后再反注册。 */
	default void UnRegister() {
	}

	default long errorCode(int code) {
		return errorCode(getId(), code);
	}

	static long errorCode(int moduleId, int code) {
		return Protocol.makeTypeId(moduleId, code);
	}

	static int getModuleId(long result) {
		return Protocol.getModuleId(result);
	}

	static int getErrorCode(long result) {
		return Protocol.getProtocolId(result);
	}
}

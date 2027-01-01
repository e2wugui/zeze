package Zeze;

import java.util.concurrent.locks.Lock;
import Zeze.Net.Protocol;

/**
 * 模块接口：名字/编号、生命周期与错误码编码。
 */
public interface IModule {
	String getFullName();

	String getName();

	int getId();

	default void lock() {
		throw new UnsupportedOperationException();
	}

	default void unlock() {
		throw new UnsupportedOperationException();
	}

	default Lock getLock() {
		throw new UnsupportedOperationException();
	}

	default String getWebPathBase() {
		return "";
	}

	default boolean isBuiltin() {
		return false;
	}

	default void Start() throws Exception {
	}

	/** Start 中途失败时也会调用。 */
	default void Stop() throws Exception {
	}

	/**
	 * 整个程序完全准备好，然后可以非常安全的在这里执行任意的启动代码，比如Timer。
	 */
	default void StartLast() throws Exception {
	}

	/**
	 * 与 StartLast 配对，允许多应用协调时提前通知。StartLast 部分启动失败时也会调用。
	 */
	default void StopBefore() throws Exception {
	}

	default void Initialize(AppBase app) throws Exception {
	}

	default void Register() {
	}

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

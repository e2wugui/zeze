package Zeze.Transaction;

import Zeze.Serialize.Serializable;

/** 带有稳定 {@link #typeId()} 标识的可序列化对象，限定为 {@link Bean} 与 {@link Data}。 */
public sealed interface TypedSerializable extends Serializable permits Bean, Data {
	long typeId();
}

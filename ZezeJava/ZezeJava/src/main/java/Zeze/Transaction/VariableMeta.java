package Zeze.Transaction;

/** Bean / BeanKey 字段结构元信息（供 日志解码端遍历类型依赖）。 */
public record VariableMeta(int id, String name, String type, String key, String value) {
}

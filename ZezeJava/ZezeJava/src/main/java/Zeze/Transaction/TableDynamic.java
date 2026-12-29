package Zeze.Transaction;

import java.sql.ResultSet;
import java.sql.SQLException;
import Zeze.Application;
import Zeze.Metadata.Schema;
import Zeze.Serialize.SQLStatement;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.StableHash;

/**
 * 具体做法是正常定义母表，然后动态表使用相同的 K,V 创建。
 */
public class TableDynamic<K extends Comparable<K>, V extends Bean> extends TableX<K, V> {
	private final TableX<K, V> template;

	public TableDynamic(Application zeze, String tableName, TableX<K, V> template) {
		super(StableHash.hash32(tableName), tableName, null, template.getKeyCheckMode());
		this.template = template;
		var dbName = zeze.getConfig().getTableConf(template.getName()).getDatabaseName();
		zeze.openDynamicTable(dbName, this, Schema.tableDefOf(template));
	}

	public final TableX<K, V> getTemplate() {
		return template;
	}

	@Override
	protected String getConfigName() {
		return template.getName();
	}

	@Override
	public Class<? extends Comparable<?>> getKeyClass() {
		return template.getKeyClass();
	}

	@Override
	public Class<? extends Bean> getValueClass() {
		return template.getValueClass();
	}

	@Override
	public ByteBuffer encodeKey(K key) {
		return template.encodeKey(key);
	}

	@Override
	protected void checkCustomKeyLength(String tableName, K key) {
		template.checkCustomKeyLength(tableName, key);
	}

	@Override
	public K decodeKey(ByteBuffer bb) {
		return template.decodeKey(bb);
	}

	@Override
	public K decodeKeyResultSet(ResultSet rs) throws SQLException {
		throw new UnsupportedOperationException();
	}

	@Override
	public void encodeKeySQLStatement(SQLStatement st, K _v_) {
		throw new UnsupportedOperationException();
	}

	@Override
	public V newValue() {
		return template.newValue();
	}

	@Override
	public boolean isAutoKey() {
		return template.isAutoKey();
	}

	@Override
	public boolean isMemory() {
		return template.isMemory();
	}

	public void dropTable() {
		assertGlobalLeaseValid();
		var storage = getStorage();
		if (storage == null)
			throw new UnsupportedOperationException();
		storage.getDatabaseTable().drop();
	}
}

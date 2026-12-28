package Zeze.Dbh2;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.ArrayList;
import Zeze.Builtin.Dbh2.BGetResult;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDbh2BeanDecode {
	private static final byte[] LEGACY_EMPTY_VALUE = {0};

	@Test
	public void generatedSqlDecoderUsesTheBinaryDefaultForMissingValues() throws Exception {
		var row = new BGetResult();
		for (var bytes : new byte[][]{new byte[]{0, 1, -1}, new byte[0], null}) {
			var resultSet = (ResultSet)Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[]{ResultSet.class}, (proxy, method, args) -> switch (method.getName()) {
						case "getBoolean" -> false;
						case "getBytes" -> bytes;
						case "getString" -> "";
						default -> throw new UnsupportedOperationException(method.getName());
					});
			row.decodeResultSet(new ArrayList<>(), resultSet);
			if (bytes == null)
				assertSame(Binary.Empty, row.getValue());
			else
				assertArrayEquals(bytes, row.getValue().toBytes());
		}
	}

	@Test
	public void omittedBatchResetsCollectionsInPlace() {
		var key = new Binary(new byte[]{1});
		var value = new Binary(new byte[]{2});
		var bean = new BPrepareBatch();
		var data = new BPrepareBatch.Data();
		assertArrayEquals(LEGACY_EMPTY_VALUE, ByteBuffer.encode(bean).Copy());
		assertArrayEquals(LEGACY_EMPTY_VALUE, ByteBuffer.encode(data).Copy());

		var batch = bean.getBatch();
		var batchData = data.getBatch();
		batch.getPuts().put(key, value);
		batch.getDeletes().add(key);
		batch.setTid(99);
		batchData.getPuts().put(key, value);
		batchData.getDeletes().add(key);
		batchData.setTid(99);
		bean.decode(ByteBuffer.Wrap(LEGACY_EMPTY_VALUE));
		data.decode(ByteBuffer.Wrap(LEGACY_EMPTY_VALUE));

		assertSame(batch, bean.getBatch());
		assertSame(batchData, data.getBatch());
		assertTrue(batch.getPuts().isEmpty());
		assertTrue(batch.getDeletes().isEmpty());
		assertEquals(0, batch.getTid());
		assertTrue(batchData.getPuts().isEmpty());
		assertTrue(batchData.getDeletes().isEmpty());
		assertEquals(0, batchData.getTid());
	}
}

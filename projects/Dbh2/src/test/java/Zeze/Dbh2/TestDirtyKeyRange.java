package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
public class TestDirtyKeyRange {
	private RaftConfig config;
	private Bucket bucket;

	@BeforeEach
	void open(@TempDir Path home) {
		config = RaftConfig.loadFromString("<raft Name=\"\"><node Host=\"127.0.0.1\" Port=\"1\"/></raft>");
		config.setDbHome(home.toString());
		bucket = new Bucket(config);
	}

	@AfterEach
	void close() {
		if (bucket != null)
			bucket.close();
	}

	private void assertNoDirtyKeys() throws Exception {
		try (var it = bucket.getMeta().iterator()) {
			it.seek(new byte[]{Bucket.DIRTY_KEY_PREFIX});
			if (RocksDatabase.isValidOrThrow(it))
				assertNull(Bucket.decodeDirtyKey(it.key()));
		}
	}

	@Test
	void directClearPreservesAdjacentMetadataAcrossReopen() throws Exception {
		var meta = new BBucketMeta.Data();
		meta.setBucketId(42);
		bucket.saveDescriptor(new Bucket.Descriptor(Bucket.State.SERVING, meta, 0, 0, null));
		bucket.putAbortedTidOrder(1, 123);
		var order = Bucket.abortedOrderKey(1);
		var expected = bucket.getMeta().get(order);
		assertNotNull(expected);
		bucket.clearDirtyKeys();
		var keys = new Binary[]{Binary.Empty, new Binary(new byte[]{0}), new Binary(new byte[]{-1, -1})};
		for (var key : keys) {
			bucket.markDirtyKey(key);
			assertNotNull(bucket.getMeta().get(Bucket.dirtyKeyBytes(key)));
		}
		bucket.clearDirtyKeys();
		bucket.clearDirtyKeys();
		assertNoDirtyKeys();
		bucket.close();
		bucket = null;
		bucket = new Bucket(config);
		assertNoDirtyKeys();
		assertEquals(42, java.util.Objects.requireNonNull(bucket.getBucketMeta()).getBucketId());
		assertArrayEquals(expected, bucket.getMeta().get(order));
	}

	@Test
	void discardedApplyKeepsDirtyKeys() throws Exception {
		bucket.markDirtyKey(Binary.Empty);
		bucket.beginApply();
		try {
			bucket.clearDirtyKeys();
		} finally {
			bucket.endApply();
		}
		assertNotNull(bucket.getMeta().get(Bucket.dirtyKeyBytes(Binary.Empty)));
	}

	@Test
	void bulkClearAddsOneOperationAndAllowsNewMarks() throws Exception {
		bucket.beginApply();
		try {
			for (int i = 0; i < 10_000; i++)
				bucket.markDirtyKey(new Binary(new byte[]{(byte)(i >>> 8), (byte)i}));
			bucket.getBatch().commit(bucket.getWriteOptions());
		} finally {
			bucket.endApply();
		}
		var key = new Binary(new byte[]{0, 0});
		var raw = Bucket.dirtyKeyBytes(key);
		bucket.beginApply();
		try {
			bucket.putAbortedTidOrder(2, 456);
			var batch = bucket.getBatch().getWriteBatch();
			int before = batch.count();
			bucket.clearDirtyKeys();
			assertEquals(before + 1, batch.count());
			assertNotNull(bucket.getMeta().get(raw));
			assertNull(bucket.getMeta().get(Bucket.abortedOrderKey(2)));
			bucket.getBatch().commit(bucket.getWriteOptions());
		} finally {
			bucket.endApply();
		}
		assertNoDirtyKeys();
		assertNotNull(bucket.getMeta().get(Bucket.abortedOrderKey(2)));
		bucket.markDirtyKey(key);
		assertNotNull(bucket.getMeta().get(raw));
	}
}

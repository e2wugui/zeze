package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Zeze.Util.RocksDatabase;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Fast
public class TestBucketClose {
	private static void setField(Class<?> type, Object target, String name, Object value) throws Exception {
		var field = type.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	@ParameterizedTest
	@CsvSource({"true,false", "false,true", "true,true"})
	void closeAttemptsBothResourcesInOrder(boolean failBatch, boolean failDb) throws Exception {
		var db = mock(RocksDatabase.class);
		var batch = mock(RocksDatabase.Batch.class);
		var bucket = mock(Bucket.class, CALLS_REAL_METHODS);
		setField(Bucket.class, bucket, "db", db);
		setField(Bucket.class, bucket, "batch", batch);
		var batchFailure = new IllegalStateException("batch close");
		var dbFailure = new IllegalStateException("db close");
		if (failBatch)
			doThrow(batchFailure).when(batch).close();
		if (failDb)
			doThrow(dbFailure).when(db).close();

		var error = assertThrows(IllegalStateException.class, bucket::close);
		assertSame(failBatch ? batchFailure : dbFailure, error);
		assertArrayEquals(failBatch && failDb ? new Throwable[]{dbFailure} : new Throwable[0], error.getSuppressed());
		var order = inOrder(batch, db);
		order.verify(batch).close();
		order.verify(db).close();
	}

	@Test
	void stateMachineStopsAgentAndPropagatesBucketFailure() throws Exception {
		var state = new Dbh2StateMachine(null);
		var bucket = mock(Bucket.class);
		var agent = mock(CommitAgent.class);
		setField(Dbh2StateMachine.class, state, "bucket", bucket);
		setField(Dbh2StateMachine.class, state, "commitAgent", agent);
		var failure = new IllegalStateException("bucket close");
		doThrow(failure).when(bucket).close();
		assertSame(failure, assertThrows(IllegalStateException.class, state::close));
		assertNull(state.getBucket());
		verify(agent).stop();
		state.close();
		verify(bucket).close();
		verify(agent).stop();
	}
}

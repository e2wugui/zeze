package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import harness.Fast;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Fast
public class TestLoadSwitch {
	private final Dbh2StateMachine sm = new Dbh2StateMachine(null);

	@BeforeEach
	void open() throws Exception {
		var bucket = Dbh2StateMachine.class.getDeclaredField("bucket");
		bucket.setAccessible(true);
		bucket.set(sm, mock(Bucket.class));
	}

	@Test
	void disabledAndIdleSamplesHaveDifferentReadiness() {
		sm.counterGet.incrementAndGet();
		var disabled = sm.sampleLoad();
		assertFalse(disabled.enabled());
		assertEquals(0, disabled.load());
		sm.setLoadSwitch(true);
		var idle = sm.sampleLoad();
		assertTrue(idle.enabled());
		assertSame(sm.getBucket(), idle.bucket());
		assertEquals(0, idle.load());
		sm.counterGet.incrementAndGet();
		assertTrue(sm.sampleLoad().load() > 0);
		assertEquals(0, sm.load());
	}

	@Test
	void loadWindowFloorsAtOneMillisecondWithoutTruncatingLongerIntervals() {
		assertEquals(0.001f, Dbh2StateMachine.loadWindowSeconds(0));
		assertEquals(0.001f, Dbh2StateMachine.loadWindowSeconds(999_999));
		assertEquals(0.001f, Dbh2StateMachine.loadWindowSeconds(1_000_000));
		assertEquals(0.0015f, Dbh2StateMachine.loadWindowSeconds(1_500_000));
	}

	@ParameterizedTest
	@ValueSource(longs = {60, 120})
	void repeatedEnablePreservesTimeAndCountersUntilSampled(long windowSeconds) throws Exception {
		sm.setLoadSwitch(true);
		var time = Dbh2StateMachine.class.getDeclaredField("lastReportNanos");
		time.setAccessible(true);
		long start = System.nanoTime() - TimeUnit.SECONDS.toNanos(windowSeconds);
		time.setLong(sm, start);
		sm.setLoadSwitch(true);
		assertEquals(start, time.getLong(sm));
		sm.counterGet.addAndGet(6000);
		sm.setLoadSwitch(true);
		sm.counterGet.addAndGet(6000);
		sm.setLoadSwitch(true);
		assertEquals(start, time.getLong(sm));
		long before = System.nanoTime();
		double sample = sm.load();
		long end = time.getLong(sm);
		assertTrue(end - before >= 0 && System.nanoTime() - end >= 0);
		double seconds = (end - start) / 1_000_000_000.0;
		assertEquals(120.0 / seconds, sample, 0.00001);
		assertEquals(0.0, sm.load());
	}

	@Test
	void onlyTransitionsResetTheBaseline() throws Exception {
		var time = Dbh2StateMachine.class.getDeclaredField("lastReportNanos");
		time.setAccessible(true);
		time.setLong(sm, 1);
		sm.counterGet.incrementAndGet();
		sm.setLoadSwitch(false);
		assertEquals(1, time.getLong(sm));
		sm.setLoadSwitch(true);
		assertEquals(0.0, sm.load());
		sm.counterGet.incrementAndGet();
		sm.setLoadSwitch(false);
		sm.counterGet.incrementAndGet();
		assertEquals(0.0, sm.load());
		sm.counterGet.incrementAndGet();
		sm.setLoadSwitch(true);
		assertEquals(0.0, sm.load());
		sm.counterGet.incrementAndGet();
		assertTrue(sm.load() > 0);
	}
}

package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import harness.Fast;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
	void repeatedEnablePreservesTimeAndCountersUntilSampled() throws Exception {
		sm.setLoadSwitch(true);
		var time = Dbh2StateMachine.class.getDeclaredField("lastReportTime");
		time.setAccessible(true);
		long start = System.currentTimeMillis() - 60_000;
		time.setLong(sm, start);
		sm.setLoadSwitch(true);
		assertEquals(start, time.getLong(sm));
		sm.counterGet.addAndGet(6000);
		sm.setLoadSwitch(true);
		sm.counterGet.addAndGet(6000);
		sm.setLoadSwitch(true);
		assertEquals(start, time.getLong(sm));
		double sample = sm.load();
		double seconds = (time.getLong(sm) - start) / 1000.0;
		assertEquals(120.0 / seconds, sample, 0.00001);
		assertEquals(0.0, sm.load());
	}

	@Test
	void onlyTransitionsResetTheBaseline() throws Exception {
		var time = Dbh2StateMachine.class.getDeclaredField("lastReportTime");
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

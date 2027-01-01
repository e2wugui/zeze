package Zeze.Component;

import Zeze.Application;
import Zeze.Arch.ProviderApp;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestApplicationRepeatedInitialization {
	@Test
	public void rejectsFirstAttachmentAfterStart() throws Exception {
		var conf = TakeoverTestEnv.newConf("off", 60_000, 30_000);
		var app = new Application("LateProviderAttachment", conf);
		try {
			app.start();
			assertThrows(IllegalStateException.class, () -> new ProviderApp(app));
			assertNull(app.getProviderApp());
			assertNull(app.getTimerOrNull());
		} finally {
			app.stop();
		}
	}

	@Test
	public void rejectsDuplicateProviderBeforeAndAfterStart() throws Exception {
		var conf = TakeoverTestEnv.newConf("off", 60_000, 30_000);
		var app = new Application("ApplicationRepeatedInitialization", conf);
		try {
			var provider = new ProviderApp(app);
			assertThrows(IllegalStateException.class, () -> new ProviderApp(app));
			var timer = app.getTimer();
			var safeBatch = app.getSafeBatch();
			app.start();
			assertThrows(IllegalStateException.class, () -> new ProviderApp(app));
			assertSame(provider, app.getProviderApp());

			assertSame(timer, app.getTimer());
			assertSame(safeBatch, app.getSafeBatch());
		} finally {
			app.stop();
		}
	}
}

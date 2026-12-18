package GameSim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import harness.Fast;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Fast
@Isolated
public class TestGameListenerSwitch {
	@ParameterizedTest(name = "game.listener enabled={0}")
	@ValueSource(booleans = {false, true})
	public void listenerRegistrationMatchesConfiguration(boolean enabled) throws Exception {
		var previous = System.getProperty("game.listener");
		try {
			if (enabled)
				System.setProperty("game.listener", "true");
			else
				System.clearProperty("game.listener");
			OpRecorder.init(0);
			var world = new GameWorld(new GameConfig());
			world.start();
			try {
				assertListeners(world, enabled ? 1 : 0);
			} finally {
				world.stop();
			}
		} finally {
			restore(previous);
		}
	}

	private static void assertListeners(GameWorld world, int expected) {
		var tables = world.zeze.getTables().values();
		assertFalse(tables.isEmpty());
		for (var table : tables)
			assertEquals(expected, table.getChangeListenerMap().getListeners().size(), table.getName());
	}

	private static void restore(String previous) {
		if (previous == null)
			System.clearProperty("game.listener");
		else
			System.setProperty("game.listener", previous);
	}
}

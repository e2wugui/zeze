package GameSim;

import static org.junit.jupiter.api.Assertions.assertEquals;

import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies hybrid ChangeListener registration contract:
 * when enabled, ONLY player-visible sync tables (tRole, tRoleBag, tRoleQuest) register a listener;
 * shared and internal tables stay NONE (0 listeners).
 */
@Fast
@Isolated
public class TestGameListenerSwitch {
	@ParameterizedTest(name = "game.listener enabled={0}")
	@ValueSource(booleans = {false, true})
	public void listenerRegistrationMatchesConfiguration(boolean enabled) throws Exception {
		var prevListener = System.getProperty("game.listener");
		var prevDb = System.getProperty("game.db");
		try {
			System.setProperty("game.listener", Boolean.toString(enabled));
			System.setProperty("game.db", "memory");
			OpRecorder.init(0);
			var world = new GameWorld(new GameConfig());
			world.start(false);
			try {
				int expectedHot = enabled ? 1 : 0;
				assertEquals(expectedHot, world.tRole.getChangeListenerMap().getListeners().size(), "tRole");
				assertEquals(expectedHot, world.tRoleBag.getChangeListenerMap().getListeners().size(), "tRoleBag");
				assertEquals(expectedHot, world.tRoleQuest.getChangeListenerMap().getListeners().size(), "tRoleQuest");
				// Shared & internal tables must always remain NONE.
				assertEquals(0, world.tRoleSocial.getChangeListenerMap().getListeners().size(), "tRoleSocial");
				assertEquals(0, world.tGuild.getChangeListenerMap().getListeners().size(), "tGuild");
				assertEquals(0, world.tAuctionOrder.getChangeListenerMap().getListeners().size(), "tAuctionOrder");
				assertEquals(0, world.tAuctionShard.getChangeListenerMap().getListeners().size(), "tAuctionShard");
				assertEquals(0, world.tSession.getChangeListenerMap().getListeners().size(), "tSession");
			} finally {
				world.stop();
			}
		} finally {
			restore("game.listener", prevListener);
			restore("game.db", prevDb);
		}
	}

	private static void restore(String key, @Nullable String previous) {
		if (previous == null)
			System.clearProperty(key);
		else
			System.setProperty(key, previous);
	}
}

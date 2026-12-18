package Zeze.Game;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Locale;
import Zeze.Builtin.Game.Rank.BConcurrentKey;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;

@Fast
@ForkedJvm
public class TestRankLocale {
	/**
	 * locale 无关性：同一时刻在 Locale.CHINA 与 Locale.US 下算出的周键必须相同
	 * （未钉死时 2026-12-27[周日] 在 zh_CN=(2026,week52)、en_US=(2027,week1)）。
	 * finally 恢复原 locale，避免污染其他测试。
	 */
	@Test
	public void testLocaleIndependent() {
		var orig = Locale.getDefault();
		try {
			int[][] days = {
					{2026, 12, 26}, {2026, 12, 27}, {2026, 12, 28}, {2026, 12, 31},
					{2027, 1, 1}, {2027, 1, 3}, {2027, 1, 4},
			};
			var keysChina = new BConcurrentKey[days.length];
			var keysUS = new BConcurrentKey[days.length];
			Locale.setDefault(Locale.CHINA);
			for (int i = 0; i < days.length; ++i)
				keysChina[i] = TestRankWeekKey.weekKey(days[i][0], days[i][1], days[i][2]);
			Locale.setDefault(Locale.US);
			for (int i = 0; i < days.length; ++i)
				keysUS[i] = TestRankWeekKey.weekKey(days[i][0], days[i][1], days[i][2]);
			for (int i = 0; i < days.length; ++i)
				assertEquals(keysChina[i], keysUS[i],
						days[i][0] + "-" + days[i][1] + "-" + days[i][2] + " 的周键不得随 locale 变化");
		} finally {
			Locale.setDefault(orig);
		}
	}
}

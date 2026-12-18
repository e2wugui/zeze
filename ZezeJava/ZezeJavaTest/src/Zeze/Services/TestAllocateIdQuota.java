package Zeze.Services;

import Zeze.Services.ServiceManager.Tid128Cache;
import Zeze.Util.TimeAdaptedFund;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestAllocateIdQuota {
	@Test
	public void quotaShrinksFromProtocolLimit() throws Exception {
		var fund = TimeAdaptedFund.getDefaultFund();
		var max = Tid128Cache.ALLOCATE_COUNT_MAX;
		for (int i = 0; i < 20; i++)
			Assertions.assertEquals(Math.min(32 << i, max), fund.next(max));
		Assertions.assertEquals(max, fund.get());
		var lastTime = TimeAdaptedFund.class.getDeclaredField("lastTime");
		lastTime.setAccessible(true);
		lastTime.setLong(fund, System.currentTimeMillis() - 121_000);
		Assertions.assertEquals(max / 2, fund.next(max));
		Assertions.assertEquals(max, fund.next());
		Assertions.assertEquals(max * 2, fund.next(), "其他调用方沿用无协议上限的倍增规则");
	}
}

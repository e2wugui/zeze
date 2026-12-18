package Zeze.Services.ServiceManager;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * verify数字口径（d70f0e534，收回FND4-63）：identity只开放int(serverId)，特意Integer.parseInt——
 * (Integer.MAX, Long.MAX]的数字identity（如雪花id）客户端直接拒绝。服务端isLegalServiceIdentity
 * 仍Long.parseLong，宽于客户端（客户端能过的服务端必过，不对称只在放行方向，无功能影响）。
 */
@Fast
public class TestSmAgentMisc {

	@Test
	public void testVerifyIntOnlyIdentity() {
		Assertions.assertThrows(NumberFormatException.class, () -> AbstractAgent.verify("9223372036854775807"),
				"Long.MAX identity必须拒绝（只开放int，d70f0e534）");
		Assertions.assertThrows(NumberFormatException.class, () -> AbstractAgent.verify("2147483648"),
				"Integer.MAX+1必须拒绝（只开放int）");
		Assertions.assertDoesNotThrow(() -> AbstractAgent.verify("123"));
		Assertions.assertDoesNotThrow(() -> AbstractAgent.verify("@named"));
		Assertions.assertThrows(NumberFormatException.class, () -> AbstractAgent.verify("abc"));
	}
}

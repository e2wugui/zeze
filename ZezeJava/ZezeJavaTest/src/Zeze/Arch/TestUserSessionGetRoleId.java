package Zeze.Arch;

import Zeze.Arch.LinkdUserSession;
import Zeze.Arch.ProviderUserSession;
import Zeze.Builtin.Provider.Dispatch;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

// N-26回归：BUserState.context是登录身份槽——Game角色模式存roleId数字串，
// Arch账号模式存clientId（任意字符串，见Online.java:1783 setContext(getClientId())）。
// getRoleId()无条件Long.parseLong，账号模式下抛NumberFormatException；
// 开协议日志时ProcessDispatch的Recv/Send日志分支在try内触发NFE，
// 被当成协议异常sendKick(ErrorProtocolException)，玩家发正常请求即被踢。
// 约定：账号模式没有roleId概念，getRoleId()应返回null（调用点已有null兜底：
// 日志用-linkSid，LinkdProvider返回错误码21）。
@Fast
public class TestUserSessionGetRoleId {
	@Test
	public void sessionRoleIdTracksContextChanges() {
		var session = new LinkdUserSession(1);
		checkRoleId(session, "device-abc-123", null);
		checkRoleId(session, "", null);
		checkRoleId(session, "123456", 123456L);
	}

	private static void checkRoleId(LinkdUserSession session, String context, @Nullable Long expected) {
		var dispatch = new Dispatch();
		dispatch.Argument.setContext(context);
		session.getUserState().setContext(context);
		Assertions.assertAll("context=" + context,
				() -> Assertions.assertEquals(expected, new ProviderUserSession(dispatch).getRoleId(), "Provider"),
				() -> Assertions.assertEquals(expected, session.getRoleId(), "Linkd"));
	}
}

import ClientGame.App;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class Program {
	public synchronized static void main(String[] args) throws Exception {
		var app = App.startInstance(App.Transport.TCP);
		try {
			var token = app.onLinkConnectedFuture.get(30, java.util.concurrent.TimeUnit.SECONDS);
			app.ClientGame_Login.auth(token, "TestAccount");
			var role = app.ClientGame_Login.getOrCreateRole("TestRole");
			app.Zeze_Builtin_Game_Online.login(role.getId());
			app.ClientGame_Equip.reportLogin(role.getId());
			Program.class.wait();
		} finally {
			App.stopInstance();
		}
	}
}

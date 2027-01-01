import ClientGame.App;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class Program {
	public synchronized static void main(String[] args) throws Exception {
		Zeze.Metadata.Schema.builder().modules(App.moduleClasses()).build();
		try (var app = App.create(App.Transport.TCP)) {
			app.start();
			var token = app.onLinkConnectedFuture.get(30, java.util.concurrent.TimeUnit.SECONDS);
			app.ClientGame_Login.auth(token, "TestAccount");
			var role = app.ClientGame_Login.getOrCreateRole("TestRole");
			app.Zeze_Builtin_Game_Online.login(role.getId());
			app.ClientGame_Equip.reportLogin(role.getId());
			Program.class.wait();
		}
	}
}

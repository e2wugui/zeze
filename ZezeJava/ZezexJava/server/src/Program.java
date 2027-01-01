import Zeze.Services.Daemon;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class Program {
	public synchronized static void main(String[] args) throws Exception {
		System.setProperty(Daemon.propertyNameClearInUse, "true");
		if (Game.App.generateRedirectSourcesIfRequested(args))
			return;
		try (var app = Game.App.create(args)) {
			app.start();
			Program.class.wait();
		}
	}
}

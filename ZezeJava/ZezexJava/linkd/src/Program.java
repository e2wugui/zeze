import Zezex.App;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class Program {
	public synchronized static void main(String[] args) throws Exception {
		Zeze.Metadata.Schema.builder().modules(App.moduleClasses()).build();
		try (var app = App.create(args)) {
			app.start();
			Program.class.wait();
		}
	}
}

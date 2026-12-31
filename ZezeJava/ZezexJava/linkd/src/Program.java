import Zezex.App;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class Program {
	public synchronized static void main(String[] args) throws Exception {
		App.startInstance(args);
		try {
			Program.class.wait();
		} finally {
			App.stopInstance();
		}
	}
}

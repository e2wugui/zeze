package Zezex;

public class StartLinkd {
	public static synchronized void main(String[] args) throws Exception {
		var linkd = App.create(-1, 12000, 15000);
		try {
			linkd.start();
			StartLinkd.class.wait();
		} finally {
			linkd.stop();
		}
	}
}

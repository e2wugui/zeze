package Zeze.Metadata;

import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.SchemaAssembler.Graph;
import Zeze.Util.Action1;

/** 每次装配独占一份运行态。开表期间读者仍可无锁取得上一次成功安装的快照。 */
public final class SchemaRuntime {
	private final Graph installed;
	private volatile SchemaSnapshot snapshot;
	private boolean opening;

	SchemaRuntime(Graph installed) {
		this.installed = installed;
		snapshot = installed.snapshot();
	}

	public SchemaSnapshot snapshot() {
		return snapshot;
	}

	/** 回调只接收本次增量。开表和发布都成功后才安装，失败时允许重试。 */
	public void openTable(String name, TableDef definition, Action1<SchemaSnapshot> openAndPublish)
			throws Exception {
		beginOpening(name);
		try {
			var delta = installed.prepare(name, definition);
			openAndPublish.run(delta.snapshot());
			install(delta);
		} finally {
			endOpening();
		}
	}

	private synchronized void beginOpening(String name) {
		if (opening)
			throw new IllegalStateException("Schema installation already in progress: " + name);
		opening = true;
	}

	private synchronized void install(Graph delta) {
		installed.install(delta);
		snapshot = installed.snapshot();
	}

	private synchronized void endOpening() {
		opening = false;
	}
}

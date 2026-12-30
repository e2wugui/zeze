package Zeze.Metadata;

import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.SchemaAssembler.Graph;
import Zeze.Util.Action1;
import org.jspecify.annotations.Nullable;

/** 每次装配独占一份运行态。开表期间读者仍可取得上一次成功安装的快照。 */
public final class SchemaRuntime {
	private final Graph installed;
	private @Nullable SchemaSnapshot cached;
	private boolean opening;

	SchemaRuntime(Graph installed) {
		this.installed = installed;
	}

	public synchronized SchemaSnapshot snapshot() {
		if (cached == null)
			cached = installed.snapshot();
		return cached;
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
		cached = null;
	}

	private synchronized void endOpening() {
		opening = false;
	}
}

package Zeze.Transaction;

import java.util.concurrent.ConcurrentHashMap;
import Zeze.Net.Binary;
import Zeze.Schema.DynamicDef;
import Zeze.Schemas;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.RawBean;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;

/** Only a complete, successfully decoded value may be forwarded. */
final class UnknownDynamicValue extends RawBean {
	private record Key(Class<?> project, String name, long id) {
	}

	private static final class Counter {
		long count;
		long last;
	}

	private static final ConcurrentHashMap<Key, Counter> warnings = new ConcurrentHashMap<>();
	private final DynamicDef owner;

	private UnknownDynamicValue(DynamicDef owner, long id, Binary bytes) {
		super(id, bytes);
		this.owner = owner;
	}

	static UnknownDynamicValue read(DynamicDef owner, long id, IByteBuffer bb) {
		if (!owner.extensible() || id == 0)
			throw new IllegalStateException(owner.name() + ": unknown typeId=" + id);
		var raw = new UnknownDynamicValue(owner, id, Binary.Empty);
		raw.decode(bb);
		var schemas = Schemas.current();
		var key = new Key(schemas != null ? schemas.getClass() : Schemas.class, owner.name(), id);
		var counter = warnings.computeIfAbsent(key, ignored -> new Counter());
		synchronized (counter) {
			var now = System.nanoTime();
			if (++counter.count == 1 || now - counter.last >= 60_000_000_000L) {
				counter.last = now;
				LogManager.getLogger(UnknownDynamicValue.class).warn(
						"Unknown dynamic project={} name={} typeId={} count={}", key.project, key.name, id, counter.count);
			}
		}
		return raw;
	}

	UnknownDynamicValue copyFor(@Nullable DynamicDef target) {
		if (owner != target)
			throw new IllegalArgumentException("Cannot transfer unknown " + owner.name());
		return copy();
	}

	UnknownDynamicTypeException exception() {
		return new UnknownDynamicTypeException(owner.name(), typeId());
	}

	@Override
	public UnknownDynamicValue copy() {
		return new UnknownDynamicValue(owner, typeId(), getRawData());
	}

	@Override
	public void buildString(StringBuilder sb, int level) {
		sb.append("UnknownDynamicValue(").append(typeId()).append(')');
	}
}

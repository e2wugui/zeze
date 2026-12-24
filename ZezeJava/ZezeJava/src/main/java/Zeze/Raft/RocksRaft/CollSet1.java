package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/**
 * 基础类型 Set 容器（值为可编码的普通类型）：结构修改记 LogSet1 增量日志。
 */
public class CollSet1<V> extends CollSet<V> {
	protected final SerializeHelper.CodecFuncs<V> valueCodecFuncs;
	private final int logTypeId;

	public CollSet1(Class<V> valueClass) {
		valueCodecFuncs = SerializeHelper.createCodec(valueClass);
		logTypeId = Zeze.Transaction.Bean.hash32("Zeze.Raft.RocksRaft.LogSet1<" + Reflect.getStableName(valueClass) + '>');
	}

	private CollSet1(int logTypeId, SerializeHelper.CodecFuncs<V> valueCodecFuncs) {
		this.valueCodecFuncs = valueCodecFuncs;
		this.logTypeId = logTypeId;
	}

	@Override
	public boolean add(V item) {
		if (isManaged()) {
			@SuppressWarnings("unchecked")
			//noinspection DataFlowIssue
			var setLog = (LogSet1<V>)Transaction.getCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			return setLog.add(item);
		}
		var newSet = set.plus(item);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public boolean remove(V item) {
		if (isManaged()) {
			@SuppressWarnings("unchecked")
			//noinspection DataFlowIssue
			var setLog = (LogSet1<V>)Transaction.getCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			return setLog.remove(item);
		}
		var newSet = set.minus(item);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public void clear() {
		if (isManaged()) {
			@SuppressWarnings("unchecked")
			//noinspection DataFlowIssue
			var setLog = (LogSet1<V>)Transaction.getCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			setLog.clear();
		} else
			set = Zeze.Collections.Persistents.set();
	}

	@Override
	public LogBean createLogBean() {
		var log = new LogSet1<>(logTypeId, valueCodecFuncs);
		log.setBelong(parent());
		log.setThis(this);
		log.setVariableId(variableId());
		log.setValue(set);
		return log;
	}

	@Override
	public void followerApply(Log _log) {
		@SuppressWarnings("unchecked")
		var log = (LogSet1<V>)_log;
		var modified = log.getModified();
		if (modified.isEmpty())
			return;
		ArrayList<V> adds = null;
		ArrayList<V> removes = null;
		for (var e : modified.entrySet()) {
			if (e.getValue() != null) {
				if (adds == null)
					adds = new ArrayList<>(modified.size());
				adds.add(e.getKey());
			} else {
				if (removes == null)
					removes = new ArrayList<>(modified.size());
				removes.add(e.getKey());
			}
		}
		if (adds != null)
			set = set.plusAll(adds);
		if (removes != null)
			set = set.minusAll(removes);
	}

	@SuppressWarnings("unchecked")
	@Override
	public void leaderApplyNoRecursive(Log _log) {
		set = Objects.requireNonNull(((LogSet1<V>)_log).getValue());
	}

	@Override
	protected void initChildrenRootInfo(Record.@Nullable RootInfo root) {
	}

	public void assign(CollSet1<V> other) {
		if (this == other)
			return;
		var items = other.getSet();
		if (items.isEmpty()) {
			if (size() != 0)
				clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked,DataFlowIssue
			var setLog = (LogSet1<V>)Transaction.getCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			var cur = setLog.getValue();
			if (cur != null && !cur.isEmpty())
				setLog.clear();
			setLog.addAll(items);
		} else
			set = items;
	}

	@Override
	public CollSet1<V> copy() {
		var copy = new CollSet1<>(logTypeId, valueCodecFuncs);
		copy.set = getSet();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getSet();
		bb.WriteUInt(tmp.size());
		var encoder = valueCodecFuncs.encoder;
		tmp.forEach(e -> encoder.accept(bb, e));
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = valueCodecFuncs.decoder;
		for (int i = bb.ReadUInt(); i > 0; i--)
			add(decoder.apply(bb));
	}
}

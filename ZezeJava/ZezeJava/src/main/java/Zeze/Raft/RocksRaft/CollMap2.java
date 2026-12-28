package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;

import Zeze.Collections.Persistents;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.HasManagedException;
import Zeze.Serialize.SerializeHelper;

/**
 * 管理 Bean 的 Map 容器（值类型可变 bean）：结构操作记 LogMap2 增量日志，值 bean 的字段修改记 changed。
 */
public class CollMap2<K, V extends MapValueBean> extends CollMap<K, V> {
	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	private final BeanValueFactory<V> valueFactory;
	private final int logTypeId;

	public CollMap2(Class<K> keyClass, Class<V> valueClass) {
		this(0, keyClass, valueClass);
	}

	public CollMap2(int variableId, Class<K> keyClass, Class<V> valueClass) {
		super(variableId);
		keyCodecFuncs = SerializeHelper.createCodec(keyClass);
		valueFactory = BeanValueFactory.of(valueClass);
		logTypeId = LogMap2.typeId(keyClass, valueClass);
	}

	public static <K> CollMap2<K, DynamicBean> dynamic(Class<K> keyClass, DynamicField field) {
		return new CollMap2<>(field.fieldId(), LogMap2.typeId(keyClass, DynamicBean.class),
				SerializeHelper.createCodec(keyClass), field.values());
	}

	private CollMap2(int variableId, int logTypeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs, BeanValueFactory<V> valueFactory) {
		super(variableId);
		this.keyCodecFuncs = keyCodecFuncs;
		this.valueFactory = valueFactory;
		this.logTypeId = logTypeId;
	}

	@Override
	public void add(K key, V value) {
		put(key, value);
	}

	@Override
	public void put(K key, V value) {
		valueFactory.checkValue(value);
		if (isManaged()) {
			// 先挂接再设 mapKey，避免 initRootInfo 失败时污染 bean 的 mapKey。
			value.initRootInfo(rootInfo(), this);
			value.bindMapKey(key);
			//noinspection unchecked
			var mapLog = (LogMap2<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.put(key, value);
		} else {
			if (value.isManaged())
				throw new HasManagedException();
			value.bindMapKey(key);
			map = map.plus(key, value);
		}
	}

	@Override
	public void remove(K key) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogMap2<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.remove(key);
		} else
			map = map.minus(key);
	}

	@Override
	public void clear() {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogMap2<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.clear();
		} else
			map = Zeze.Collections.Persistents.map();
	}

	@Override
	public void followerApply(Log _log) {
		valueFactory.checkLog(_log);
		@SuppressWarnings("unchecked")
		var log = (LogMap2<K, V>)_log;
		var tmp = map;
		var modified = log.getModified();
		// 安装 put 项前补全 mapKey，确保本节点切主后编辑该值时能正确编码 changed 条目。
		HashMap<K, V> puts = null;
		ArrayList<K> removes = null;
		for (var e : modified.entrySet()) {
			var v = e.getValue();
			if (v != null) {
				v.bindMapKey(e.getKey());
				v.initRootInfo(rootInfo(), this);
				if (puts == null)
					puts = new HashMap<>(modified.size() * 2);
				puts.put(e.getKey(), v);
			} else {
				if (removes == null)
					removes = new ArrayList<>(modified.size());
				removes.add(e.getKey());
			}
		}
		if (puts != null)
			tmp = tmp.plusAll(puts);
		if (removes != null)
			tmp = tmp.minusAll(removes);

		for (var e : log.getChangedWithKey().entrySet()) {
			// encode 侧已过滤无效 key，此处缺失即状态机分歧，直接抛 NPE 由 Rocks.followerApply 统一 fatalKill。
			tmp.get(e.getKey()).followerApply(e.getValue());
		}
		map = tmp;
	}

	@SuppressWarnings("unchecked")
	@Override
	public void leaderApplyNoRecursive(Log _log) {
		map = ((LogMap2<K, V>)_log).getValue();
	}

	@Override
	public LogBean createLogBean() {
		var log = new LogMap2<>(logTypeId, keyCodecFuncs, valueFactory);
		log.setBelong(parent());
		log.setThis(this);
		log.setVariableId(variableId());
		log.setValue(map);
		return log;
	}

	@Override
	protected void initChildrenRootInfo(Record.@Nullable RootInfo root) {
		if (map.isEmpty())
			return;
		map.forEach((k, v) -> {
			v.initRootInfo(root, this);
			// 未受管时临时容器可能改写定位键，挂接成功后以当前映射为准。
			v.bindMapKey(k);
		});
	}

	@SuppressWarnings("unchecked")
	public void assign(CollMap2<K, V> other) {
		if (this == other)
			return;
		var copied = Persistents.mapMapValues(other.getMap(), (k, v) -> {
			var c = (V)v.copy();
			valueFactory.checkValue(c);
			if (c.isManaged())
				throw new HasManagedException();
			c.bindMapKey(k);
			return c;
		});
		if (copied.isEmpty()) {
			if (size() != 0)
				clear();
			return;
		}
		if (isManaged()) {
			var mapLog = (LogMap2<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			copied.forEach((k, v) -> v.initRootInfo(rootInfo(), this));
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(copied);
		} else
			map = copied;
	}

	@Override
	public CollMap2<K, V> copy() {
		var copy = new CollMap2<>(0, logTypeId, keyCodecFuncs, valueFactory);
		copy.map = getMap();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var encoder = keyCodecFuncs.encoder;
		tmp.forEach((k, v) -> {
			encoder.accept(bb, k);
			v.encode(bb);
		});
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = keyCodecFuncs.decoder;
		for (int i = bb.ReadUInt(); i > 0; i--)
			put(decoder.apply(bb), valueFactory.read(bb));
	}
}

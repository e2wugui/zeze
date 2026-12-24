package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.concurrent.atomic.AtomicLong;

import Zeze.Collections.Persistents;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.KV;
import Zeze.Util.Reflect;
import Zeze.Util.Str;
import org.jspecify.annotations.Nullable;
import org.pcollections.PVector;
import Zeze.Transaction.Record.RootInfo;

/**
 * 受管数据 Bean 基类：承载 objectId、rootInfo/parent 受管关系与字段变更（Change），
 * 是表格记录与事务化集合元素的数据基元。
 * <p>按 BEAN 写出的完整值（含手写实现）须按字段号递增写标准 Tag，继承层以 1 分隔，末尾写 0。
 * decode 与 {@link IByteBuffer#SkipUnknownField(int) SkipUnknownField(BEAN)} 须消费相同范围。
 * 嵌套值按声明类型编码，例如 {@link DynamicBean} 的完整值使用 DYNAMIC。
 * 集合自身的裸 encode/decode 不能用作 BEAN 字段载荷。
 */
public abstract non-sealed class Bean implements TypedSerializable {
	public static final int OBJECT_ID_STEP = 4096; // 自增长步长。低位保留给Variable.Id。也就是，Variable.Id 最大只能是4095.
	public static final int MAX_VARIABLE_ID = OBJECT_ID_STEP - 1;
	private static final AtomicLong objectIdGen = new AtomicLong();

	private transient final long objectId = objectIdGen.addAndGet(OBJECT_ID_STEP);

	protected transient @Nullable RootInfo rootInfo;

	// Parent VariableId 是 ChangeListener 需要的属性。
	// Parent 和 TableKey 一起初始化，仅在被Table管理以后才设置。
	private transient @Nullable Bean parent;

	// VariableId 初始化分两部分：
	// 1. Bean 包含的 Bean 在构造的时候初始化，同时初始化容器的LogKey（包含 VariableId）
	// 2. Bean 加入容器时，由容器初始化。使用容器所在Bean的LogKey中的VariableId初始化。
	private transient int variableId;

	public Bean() {
	}

	public Bean(int variableId) {
		this.variableId = variableId;
	}

	public final long objectId() {
		return objectId;
	}

	public final @Nullable TableKey tableKey() {
		return rootInfo != null ? rootInfo.tableKey() : null;
	}

	public final @Nullable Bean parent() {
		return parent;
	}

	public final int variableId() {
		return variableId;
	}

	@Deprecated // 这个方法应该仅用于内部。
	public final void variableId(int value) {
		variableId = value;
	}

	/**
	 * 构建 ChangeListener 路径（每项为父 Bean 与当前层子 Bean 的 variableId）；首项由调用方预先加入。
	 */
	public final void buildChangeListenerPath(ArrayList<KV<Bean, Integer>> path) {
		for (Bean child = this, parent = this.parent; parent != null; child = parent, parent = parent.parent)
			path.add(KV.create(parent, child.variableId));
	}

	public final boolean isManaged() {
		return rootInfo != null;
	}

	// 加入受管容器即登记 rootInfo；仅 redo 路径重置所有权，终局回滚不解除（复用须重建或 copy）。
	public final void initRootInfoWithRedo(@Nullable RootInfo rootInfo, @Nullable Bean parent) {
		if (isManaged())
			Objects.requireNonNull(Transaction.getCurrent()).throwAbort("hasManaged", new HasManagedException());
		this.rootInfo = rootInfo;
		this.parent = parent;
		Transaction.whileRedo(this);
		if (rootInfo != null) // applyDelta 等非受管场景 rootInfo 为 null，子 bean 保持非受管即可
			initChildrenRootInfoWithRedo(rootInfo);
	}

	public final void initRootInfo(@Nullable RootInfo rootInfo, @Nullable Bean parent) {
		if (isManaged())
			Objects.requireNonNull(Transaction.getCurrent()).throwAbort("hasManaged", new HasManagedException());
		this.rootInfo = rootInfo;
		this.parent = parent;
		if (rootInfo != null) // 同上
			initChildrenRootInfo(rootInfo);
	}

	public final void resetRootInfo() {
		rootInfo = null;
		parent = null;
	}

	// 用在第一次加载Bean时，需要初始化它的root
	protected void initChildrenRootInfo(RootInfo root) {
	}

	protected void initChildrenRootInfoWithRedo(RootInfo root) {
	}

	public boolean negativeCheck() {
		return false;
	}

	// 重置Bean子类的所有字段
	public void reset() {
	}

	public Bean copy() {
		throw new UnsupportedOperationException(getClass().getName());
	}

	public void assign(Data data) {
		throw new UnsupportedOperationException(getClass().getName());
	}

	public Data toData() {
		throw new UnsupportedOperationException(getClass().getName());
	}

	@SuppressWarnings("unchecked")
	public static <B extends Bean, D extends Data> void toBeanList(Collection<D> fromDataList,
																   Collection<B> toBeanList) {
		if (fromDataList instanceof List<D> list && list instanceof RandomAccess) {
			for (int i = 0, n = list.size(); i < n; i++)
				toBeanList.add((B)list.get(i).toBean());
		} else {
			for (var data : fromDataList)
				toBeanList.add((B)data.toBean());
		}
	}

	@SuppressWarnings("unchecked")
	public static <B extends Bean, D extends Data> void toDataList(Collection<B> fromBeanList,
																   Collection<D> toDataList) {
		if (toDataList instanceof ArrayList<D> arr)
			arr.ensureCapacity(arr.size() + fromBeanList.size());
		if (fromBeanList instanceof PVector<B> vec) {
			Persistents.forEach(vec, toDataList, (dst, bean) -> dst.add((D)bean.toData()));
		} else {
			for (var bean : fromBeanList)
				toDataList.add((D)bean.toData());
		}
	}

	@SuppressWarnings("unchecked")
	public static <K, B extends Bean, D extends Data> void toBeanMap(Map<K, D> fromDataMap,
																	 Map<K, B> toBeanMap) {
		fromDataMap.forEach((k, v) -> toBeanMap.put(k, (B)v.toBean()));
	}

	@SuppressWarnings("unchecked")
	public static <K, B extends Bean, D extends Data> void toDataMap(Map<K, B> fromBeanMap,
																	 Map<K, D> toDataMap) {
		fromBeanMap.forEach((k, v) -> toDataMap.put(k, (D)v.toData()));
	}

	public void buildString(StringBuilder sb, int level) {
		sb.append(Str.indent(level)).append('{').append(this).append('}');
	}

	// Bean 类型 Id（用于 dynamic 等场景）；生成类总是覆写，默认按类名哈希。
	@Override
	public long typeId() {
		return hash64(getClass().getName());
	}

	// 持久化 TypeId 依赖此 Knuth 哈希算法，不得变更。
	public static long hash64(long initial, String name, int n) {
		long hashedValue = initial;
		for (int i = 0; i < n; i++)
			hashedValue = (hashedValue + name.charAt(i)) * 3074457345618258799L;
		return hashedValue;
	}

	public static long hash64(String name, int n) {
		return hash64(3074457345618258791L, name, n);
	}

	public static long hash64(String name) {
		return hash64(name, name.length());
	}

	public static long hash64(long initial, String name) {
		return hash64(initial, name, name.length());
	}

	public static long hash64(long initial, char c) {
		return (initial + c) * 3074457345618258799L;
	}

	public static int hash32(String name) {
		long hash64 = hash64(name);
		return (int)(hash64 ^ (hash64 >> 32));
	}

	// PMap<K, V>
	public static int hashLog(long initial, Class<?> key, Class<?> value) {
		return hashLog(initial, Reflect.getStableName(key), Reflect.getStableName(value));
	}

	// PMap<K, V>
	public static int hashLog(long initial, String key, String value) {
		var hash64 = hash64(initial, key);
		hash64 = hash64(hash64(hash64, ','), ' ');
		hash64 = hash64(hash64, value);
		hash64 = hash64(hash64, '>');
		return (int)(hash64 ^ (hash64 >> 32));
	}

	// PList<V>
	public static int hashLog(long initial, Class<?> value) {
		return hashLog(initial, Reflect.getStableName(value));
	}

	// PList<V>
	public static int hashLog(long initial, String value) {
		var hash64 = hash64(initial, value);
		hash64 = hash64(hash64, '>');
		return (int)(hash64 ^ (hash64 >> 32));
	}

	// 生成子类在放入集合前返回 null，基类不支持。
	public @Nullable Object mapKey() {
		throw new UnsupportedOperationException(getClass().getName());
	}

	public void mapKey(Object mapKey) {
		throw new UnsupportedOperationException(getClass().getName());
	}

	/**
	 * 仅对非受管 Bean 从增量字节流原地复现字段变更；遇到未知字段按 wire tag 跳过。
	 * 失败时目标对象可能处于部分修改状态，调用方不应继续复用该对象。
	 */
	public final void applyDelta(IByteBuffer bb) {
		if (isManaged())
			throw new IllegalStateException("cannot apply delta to a managed bean: " + getClass().getName());
		applyDeltaImpl(bb);
	}

	/** 在非受管目标上读取增量。普通 Bean 只需覆写 applyDeltaField，专用增量格式覆写此方法。 */
	protected void applyDeltaImpl(IByteBuffer bb) {
		int varId = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			int delta = bb.ReadTagSize(tag);
			if (delta == 0 || delta > Integer.MAX_VALUE - varId)
				throw new IllegalStateException("invalid delta field id after " + varId + ": +" + delta);
			varId += delta;
			if (!applyDeltaField(varId, tag, bb))
				bb.SkipUnknownField(tag);
		}
	}

	/** 供子类按字段号分发增量应用；返回 false 表示当前类未声明该字段，由外层跳过。 */
	protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
		return false;
	}

	/** 已知复合字段的增量始终是 BEAN，包括完整值类型为 DYNAMIC 的字段。 */
	public final void applyDelta(int tag, IByteBuffer bb) {
		if ((tag & IByteBuffer.TAG_MASK) != IByteBuffer.BEAN)
			throw new IllegalStateException("expected BEAN delta for " + getClass().getName() + ", tag=" + tag);
		applyDelta(bb);
	}

	/**
	 * 基于最终保存点日志创建变更消费节点；null 表示无结构日志，借用的 Bean 与集合笔记仅在提交持锁期间有效。
	 */
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		return new BeanChange(variableId, this);
	}

	// 表记录数据版本号，供子类覆写。
	public long version() {
		return 0;
	}

	public String versionVarName() {
		return "";
	}

	// 供同包 Transaction.finalCommit 更新版本号
	protected void version(long newVersion) {
	}

	public static String parentsToName(Collection<String> parents) {
		if (parents.isEmpty())
			return "";

		var sb = new StringBuilder();
		for (var name : parents)
			sb.append(name).append('_');
		return sb.toString();
	}

	public Bean toPrevious() {
		return this;
	}

	public ArrayList<VariableMeta> variables() {
		return new ArrayList<>();
	}

	/** 返回 0 表示无独立的集合事务日志。 */
	public long changeLogKey() {
		return 0;
	}
}

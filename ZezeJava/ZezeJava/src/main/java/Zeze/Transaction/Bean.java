package Zeze.Transaction;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import Zeze.Serialize.IByteBuffer;
import Zeze.Util.StableHash;
import Zeze.Util.Str;
import org.jspecify.annotations.Nullable;
import Zeze.Transaction.Record.RootInfo;

/**
 * Bean 是支持事务的可变数据对象。
 *
 * <p>新建的 Bean 未受管，可以像普通 Java 对象一样直接读写。
 * 加入表格或受管对象后，字段修改由事务自动追踪，
 * 随事务提交或回滚。
 *
 * <p>一条表格记录由一棵 Bean 树构成，事务集合也是 Bean。
 * 每个受管 Bean 只能挂接一次。修改已有 Bean 时，
 * 直接修改其字段即可，无须重新写回父对象或集合。
 *
 * <p>需要独立副本时使用 {@link #copy()}，
 * 需要脱离事务的数据快照时使用 {@link #toData()}。
 *
 * @see #isManaged()
 * @see Data
 */
public abstract non-sealed class Bean implements TypedSerializable {
	public static final int OBJECT_ID_STEP = 4096; // 自增长步长。低位保留给Variable.Id。也就是，Variable.Id 最大只能是4095.
	public static final int MAX_VARIABLE_ID = OBJECT_ID_STEP - 1;
	private static final AtomicLong objectIdGen = new AtomicLong();

	/** 当前进程内的对象标识，用于定位此 Bean 各字段的事务日志。 */
	private transient final long objectId = objectIdGen.addAndGet(OBJECT_ID_STEP);

	/** 所属记录的信息。同一条记录中的受管 Bean 共享此信息，未受管时为 null。 */
	protected transient @Nullable RootInfo rootInfo;

	/** 直接包含此 Bean 的父对象。记录根 Bean 没有父对象。 */
	private transient @Nullable Bean parent;

	/** 此 Bean 在父对象中的字段编号，用于定位字段及其变更。 */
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
	 * 返回此 Bean 是否已纳入事务管理。
	 *
	 * <p>Bean 在加入表格或受管对象时成为受管对象。
	 * 从集合中删除、被其他 Bean 替换或事务最终回滚，
	 * 都不会使其自动恢复为未受管对象。
	 *
	 * <p>受管状态不代表此 Bean 仍在原来的位置，
	 * 也不代表当前线程正在执行事务。
	 */
	public final boolean isManaged() {
		return rootInfo != null;
	}

	/**
	 * 框架事务写入时的挂接入口，仅供框架和生成代码调用。
	 * 业务代码通过表、字段或集合写入未受管的 Bean，由框架完成挂接。
	 *
	 * <p>传入记录信息后，此 Bean 及其子 Bean 立即受管。
	 * 当前事务会登记本次挂接，以便重试时清除归属并重新执行业务代码。
	 * 事务最终回滚时保留受管关系，不允许将该对象再次挂接。
	 */
	public final void initRootInfoWithRedo(@Nullable RootInfo rootInfo, @Nullable Bean parent) {
		attach(rootInfo, parent, true);
	}

	/**
	 * 框架装载记录或回放数据时的挂接入口，仅供框架和生成代码调用。
	 *
	 * <p>传入记录信息时递归挂接子 Bean。传入 {@code null} 时仅设置父对象，
	 * 不进入受管状态，也不递归挂接子 Bean。此方法不登记事务重试清理，
	 * 事务写入时由框架调用 {@link #initRootInfoWithRedo}。
	 */
	public final void initRootInfo(@Nullable RootInfo rootInfo, @Nullable Bean parent) {
		attach(rootInfo, parent, false);
	}

	private void attach(@Nullable RootInfo root, @Nullable Bean owner, boolean withRedo) {
		if (isManaged())
			Transaction.requireCurrent().throwAbort("hasManaged", new HasManagedException());
		rootInfo = root;
		parent = owner;
		if (withRedo)
			Transaction.whileRedo(this);
		if (root == null) // applyDelta 等非受管场景只记录父对象，不递归挂接。
			return;
		if (withRedo)
			initChildrenRootInfoWithRedo(root);
		else
			initChildrenRootInfo(root);
	}

	/** 仅清除此节点的归属，供事务重试和共享空 Bean 拒绝挂接时使用。 */
	final void resetRootInfo() {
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

	public void buildString(StringBuilder sb, int level) {
		sb.append(Str.indent(level)).append('{').append(this).append('}');
	}

	// Bean 类型 Id（用于 dynamic 等场景）；生成类总是覆写，默认按类名哈希。
	@Override
	public long typeId() {
		return StableHash.hash64(getClass().getName());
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

	// 由框架在记录提交时更新版本号。
	protected void version(long newVersion) {
	}

	public ArrayList<VariableMeta> variables() {
		return new ArrayList<>();
	}

	/** 返回 0 表示无独立的集合事务日志。 */
	public long changeLogKey() {
		return 0;
	}
}

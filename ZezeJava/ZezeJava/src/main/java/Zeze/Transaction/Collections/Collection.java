package Zeze.Transaction.Collections;

import java.util.Map;

import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Record.RootInfo;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;
import org.jspecify.annotations.Nullable;

/** 事务集合容器（PList/PMap/PSet 等）的公共基类。 */
public abstract class Collection extends Bean {
	private transient final int variableId;

	protected Collection() {
		this(0);
	}

	protected Collection(int variableId) {
		if (variableId < 0 || variableId > MAX_VARIABLE_ID)
			throw new IllegalArgumentException("invalid variableId=" + variableId);
		this.variableId = variableId;
	}

	public final int variableId() {
		return variableId;
	}

	// 限制未验证输入引起的初始预分配，同时避免 HashMap 负载因子容量计算溢出。
	static int initialDecodeCapacity(int count) {
		return Math.min(count, 0x10000);
	}

	/** 仅在事务日志缓存未命中时调用；嵌套保存点沿用该采集模式。 */
	public abstract TransactionLog createLog(ChangeCaptureMode mode);

	@Override
	public abstract BeanChange createChange(@Nullable TransactionLog finalLog);

	final void attachChild(@Nullable RootInfo root, Bean child, boolean withRedo) {
		if (withRedo)
			child.initRootInfoWithRedo(root, this);
		else
			child.initRootInfo(root, this);
	}

	/** 写入前由调用方完成参数和事务写权限检查。 */
	final void attachChildWithRedo(Bean child) {
		attachChild(rootInfo, child, true);
	}

	/** 装载或回放时不登记 redo。回放到非受管集合时仍保留父对象。 */
	final void attachChild(Bean child) {
		attachChild(rootInfo, child, false);
	}

	private void attachMapValue(@Nullable RootInfo root, Object key, MapValueBean value, boolean withRedo) {
		attachChild(root, value, withRedo);
		// 挂接成功后才绑定最终键，避免重复挂接失败时改写原容器的定位信息。
		value.bindMapKey(key);
	}

	final void attachMapValueWithRedo(Object key, MapValueBean value) {
		attachMapValue(rootInfo, key, value, true);
	}

	final void attachMapValue(Object key, MapValueBean value) {
		attachMapValue(rootInfo, key, value, false);
	}

	final void attachMapValues(RootInfo root, Map<?, ? extends MapValueBean> values, boolean withRedo) {
		if (!values.isEmpty())
			values.forEach((key, value) -> attachMapValue(root, key, value, withRedo));
	}

	/** 临时映射可以借用受管值，只有未受管值允许暂存定位键。 */
	static void stageMapValue(Object key, MapValueBean value) {
		if (!value.isManaged())
			value.bindMapKey(key);
	}

	final Bean requireParent() {
		var owner = parent();
		if (owner == null)
			throw new IllegalStateException("Collection has no parent: " + getClass().getName());
		return owner;
	}

	@Override
	public long changeLogKey() {
		var owner = parent();
		return owner != null ? owner.objectId() + variableId() : 0;
	}
}

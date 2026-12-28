// auto-generated @formatter:off
package demo.ModuleGTable;

import org.jspecify.annotations.Nullable;

public final class Bean1Family extends Zeze.Transaction.DynamicBean.Typed<Bean1Family> {
    public static final long TYPEID_demo_ModuleGTable_Bean1 = -7194090735740848088L;

    public Bean1Family() {
        this(0);
    }

    public Bean1Family(int variableId) {
        super(variableId);
    }

    private Bean1Family(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new Bean1Family(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == -7194090735740848088L)
            return -7194090735740848088L; // demo.ModuleGTable.Bean1
        throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.ModuleGTable.Bean1Family:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == -7194090735740848088L)
            return new demo.ModuleGTable.Bean1();
        return null;
    }
}

// auto-generated @formatter:off
package dynamicred.Demo;

import org.jspecify.annotations.Nullable;

public final class LineValue extends Zeze.Transaction.DynamicBean.Typed<LineValue> {
    public static final long TYPEID_dynamicred_Demo_Line = 11L;

    public LineValue() {
        this(0);
    }

    public LineValue(int variableId) {
        super(variableId);
    }

    private LineValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new LineValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 5260758296393585156L)
            return 11L; // dynamicred.Demo.Line
        throw new UnsupportedOperationException("Unknown Bean! dynamic@dynamicred.Demo.LineValue:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 11L)
            return new dynamicred.Demo.Line();
        return null;
    }
}

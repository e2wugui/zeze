// auto-generated @formatter:off
package Zeze.Builtin.Timer;

import org.jspecify.annotations.Nullable;

public final class TimerObj extends Zeze.Transaction.DynamicBean.Typed<TimerObj> {
    public static final long TYPEID_Zeze_Builtin_Timer_BCronTimer = -6995089347718168392L;
    public static final long TYPEID_Zeze_Builtin_Timer_BSimpleTimer = 1832177636612857692L;

    public TimerObj() {
        this(0);
    }

    public TimerObj(int variableId) {
        super(variableId);
    }

    private TimerObj(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new TimerObj(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == -6995089347718168392L)
            return -6995089347718168392L; // Zeze.Builtin.Timer.BCronTimer
        if (_t_ == 1832177636612857692L)
            return 1832177636612857692L; // Zeze.Builtin.Timer.BSimpleTimer
        throw new UnsupportedOperationException("Unknown Bean! dynamic@Zeze.Builtin.Timer.TimerObj:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == -6995089347718168392L)
            return new Zeze.Builtin.Timer.BCronTimer();
        if (_t_ == 1832177636612857692L)
            return new Zeze.Builtin.Timer.BSimpleTimer();
        return null;
    }
}

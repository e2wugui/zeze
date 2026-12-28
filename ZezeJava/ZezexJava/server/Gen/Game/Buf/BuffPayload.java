// auto-generated @formatter:off
package Game.Buf;

import org.jspecify.annotations.Nullable;

public final class BuffPayload extends Zeze.Transaction.DynamicBean.Typed<BuffPayload> {
    public static final long TYPEID_Game_Buf_BBufExtra = 7506982410669108623L;

    public BuffPayload() {
        this(0);
    }

    public BuffPayload(int variableId) {
        super(variableId);
    }

    private BuffPayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new BuffPayload(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 7506982410669108623L)
            return 7506982410669108623L; // Game.Buf.BBufExtra
        throw new UnsupportedOperationException("Unknown Bean! dynamic@Game.Buf.BuffPayload:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 7506982410669108623L)
            return new Game.Buf.BBufExtra();
        return null;
    }
}

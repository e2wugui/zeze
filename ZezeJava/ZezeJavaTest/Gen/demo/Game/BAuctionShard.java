// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAuctionShard extends Zeze.Transaction.Bean implements BAuctionShardReadOnly {
    public static final long TYPEID = -5035120027407192819L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAuctionShard.class, TYPEID, BAuctionShard::new)
            .field(1, "ShardId", "int")
            .map(2, "ActiveOrders", "long", "long")
            .field(3, "TotalListed", "long")
            .field(4, "TotalSold", "long")
            .build();

    private int _ShardId;
    private final Zeze.Transaction.Collections.PMap1<Long, Long> _ActiveOrders;
    private static final Zeze.Transaction.Collections.Map1Meta<Long, Long> meta2_ActiveOrders
            = Zeze.Transaction.Collections.Map1Meta.get(Long.class, Long.class);

    private long _TotalListed;
    private long _TotalSold;

    private static final java.lang.invoke.VarHandle vh_ShardId;
    private static final java.lang.invoke.VarHandle vh_TotalListed;
    private static final java.lang.invoke.VarHandle vh_TotalSold;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ShardId = _l_.findVarHandle(BAuctionShard.class, "_ShardId", int.class);
            vh_TotalListed = _l_.findVarHandle(BAuctionShard.class, "_TotalListed", long.class);
            vh_TotalSold = _l_.findVarHandle(BAuctionShard.class, "_TotalSold", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getShardId() {
        if (!isManaged())
            return _ShardId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ShardId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _ShardId;
    }

    public void setShardId(int _v_) {
        if (!isManaged()) {
            _ShardId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_ShardId, _v_));
    }

    public Zeze.Transaction.Collections.PMap1<Long, Long> getActiveOrders() {
        return _ActiveOrders;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Long, Long> getActiveOrdersReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_ActiveOrders);
    }

    @Override
    public long getTotalListed() {
        if (!isManaged())
            return _TotalListed;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TotalListed;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _TotalListed;
    }

    public void setTotalListed(long _v_) {
        if (!isManaged()) {
            _TotalListed = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_TotalListed, _v_));
    }

    @Override
    public long getTotalSold() {
        if (!isManaged())
            return _TotalSold;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TotalSold;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _TotalSold;
    }

    public void setTotalSold(long _v_) {
        if (!isManaged()) {
            _TotalSold = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_TotalSold, _v_));
    }

    public BAuctionShard() {
        _ActiveOrders = new Zeze.Transaction.Collections.PMap1<>(2, meta2_ActiveOrders);
    }

    public BAuctionShard(int _ShardId_, long _TotalListed_, long _TotalSold_) {
        _ShardId = _ShardId_;
        _ActiveOrders = new Zeze.Transaction.Collections.PMap1<>(2, meta2_ActiveOrders);
        _TotalListed = _TotalListed_;
        _TotalSold = _TotalSold_;
    }

    @Override
    public void reset() {
        setShardId(0);
        _ActiveOrders.clear();
        setTotalListed(0);
        setTotalSold(0);
        _unknown_ = null;
    }

    public void assign(BAuctionShard _o_) {
        if (_o_ == this)
            return;
        setShardId(_o_.getShardId());
        _ActiveOrders.assign(_o_._ActiveOrders);
        setTotalListed(_o_.getTotalListed());
        setTotalSold(_o_.getTotalSold());
        _unknown_ = _o_._unknown_;
    }

    public BAuctionShard copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAuctionShard copy() {
        var _c_ = new BAuctionShard();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAuctionShard _a_, BAuctionShard _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    @Override
    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("demo.Game.BAuctionShard: {\n");
        _s_.append(_i1_).append("ShardId=").append(getShardId()).append(",\n");
        _s_.append(_i1_).append("ActiveOrders={");
        if (!_ActiveOrders.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _ActiveOrders.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_ActiveOrders.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("TotalListed=").append(getTotalListed()).append(",\n");
        _s_.append(_i1_).append("TotalSold=").append(getTotalSold()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get();
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_);
    }

    private byte @Nullable [] _unknown_;

    public byte @Nullable [] unknown() {
        return _unknown_;
    }

    public void clearUnknown() {
        _unknown_ = null;
    }

    @Override
    public void encode(ByteBuffer _o_) {
        ByteBuffer _u_ = null;
        var _ua_ = _unknown_;
        var _ui_ = _ua_ != null ? (_u_ = ByteBuffer.Wrap(_ua_)).readUnknownIndex() : Long.MAX_VALUE;
        int _i_ = 0;
        {
            int _x_ = getShardId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _ActiveOrders.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            long _x_ = getTotalListed();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getTotalSold();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.writeAllUnknownFields(_i_, _ui_, _u_);
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        ByteBuffer _u_ = null;
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            setShardId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setShardId(0);
        if (_i_ == 2) {
            var _x_ = _ActiveOrders;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadLong(_s_);
                    var _v_ = _o_.ReadLong(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ActiveOrders.clear();
        if (_i_ == 3) {
            setTotalListed(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTotalListed(0);
        if (_i_ == 4) {
            setTotalSold(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTotalSold(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAuctionShard))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAuctionShard)_o_;
        if (getShardId() != _b_.getShardId())
            return false;
        if (!_ActiveOrders.equals(_b_._ActiveOrders))
            return false;
        if (getTotalListed() != _b_.getTotalListed())
            return false;
        if (getTotalSold() != _b_.getTotalSold())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _ActiveOrders.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _ActiveOrders.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getShardId() < 0)
            return true;
        for (var _v_ : _ActiveOrders.values()) {
            if (_v_ < 0)
                return true;
        }
        if (getTotalListed() < 0)
            return true;
        if (getTotalSold() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ShardId = _o_.ReadInt(_t_); return true;
        case 2: _ActiveOrders.applyDelta(_t_, _o_); return true;
        case 3: _TotalListed = _o_.ReadLong(_t_); return true;
        case 4: _TotalSold = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setShardId(_r_.getInt(_pn_ + "ShardId"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "ActiveOrders", _ActiveOrders, _r_.getString(_pn_ + "ActiveOrders"));
        setTotalListed(_r_.getLong(_pn_ + "TotalListed"));
        setTotalSold(_r_.getLong(_pn_ + "TotalSold"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "ShardId", getShardId());
        _s_.appendString(_pn_ + "ActiveOrders", Zeze.Serialize.Helper.encodeJson(_ActiveOrders));
        _s_.appendLong(_pn_ + "TotalListed", getTotalListed());
        _s_.appendLong(_pn_ + "TotalSold", getTotalSold());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ShardId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "ActiveOrders", "map", "long", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "TotalListed", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "TotalSold", "long", "", ""));
        return _v_;
    }
}

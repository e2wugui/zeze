// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAuctionOrder extends Zeze.Transaction.Bean implements BAuctionOrderReadOnly {
    public static final long TYPEID = -8716878741453861587L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAuctionOrder.class, TYPEID, BAuctionOrder::new)
            .field(1, "OrderId", "long")
            .field(2, "SellerId", "long")
            .field(3, "Item", BItem.class)
            .field(4, "Price", "long")
            .field(5, "ShardId", "int")
            .field(6, "CreateTimeMs", "long")
            .field(7, "ExpireTimeMs", "long")
            .field(8, "Status", "int")
            .field(9, "TimerId", "string")
            .build();

    private long _OrderId;
    private long _SellerId;
    private final Zeze.Transaction.Collections.CollOne<demo.Game.BItem> _Item;
    private long _Price;
    private int _ShardId;
    private long _CreateTimeMs;
    private long _ExpireTimeMs;
    private int _Status;
    private String _TimerId;

    private static final java.lang.invoke.VarHandle vh_OrderId;
    private static final java.lang.invoke.VarHandle vh_SellerId;
    private static final java.lang.invoke.VarHandle vh_Price;
    private static final java.lang.invoke.VarHandle vh_ShardId;
    private static final java.lang.invoke.VarHandle vh_CreateTimeMs;
    private static final java.lang.invoke.VarHandle vh_ExpireTimeMs;
    private static final java.lang.invoke.VarHandle vh_Status;
    private static final java.lang.invoke.VarHandle vh_TimerId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_OrderId = _l_.findVarHandle(BAuctionOrder.class, "_OrderId", long.class);
            vh_SellerId = _l_.findVarHandle(BAuctionOrder.class, "_SellerId", long.class);
            vh_Price = _l_.findVarHandle(BAuctionOrder.class, "_Price", long.class);
            vh_ShardId = _l_.findVarHandle(BAuctionOrder.class, "_ShardId", int.class);
            vh_CreateTimeMs = _l_.findVarHandle(BAuctionOrder.class, "_CreateTimeMs", long.class);
            vh_ExpireTimeMs = _l_.findVarHandle(BAuctionOrder.class, "_ExpireTimeMs", long.class);
            vh_Status = _l_.findVarHandle(BAuctionOrder.class, "_Status", int.class);
            vh_TimerId = _l_.findVarHandle(BAuctionOrder.class, "_TimerId", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getOrderId() {
        if (!isManaged())
            return _OrderId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _OrderId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _OrderId;
    }

    public void setOrderId(long _v_) {
        if (!isManaged()) {
            _OrderId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_OrderId, _v_));
    }

    @Override
    public long getSellerId() {
        if (!isManaged())
            return _SellerId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SellerId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _SellerId;
    }

    public void setSellerId(long _v_) {
        if (!isManaged()) {
            _SellerId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_SellerId, _v_));
    }

    public demo.Game.BItem getItem() {
        return _Item.getValue();
    }

    public void setItem(demo.Game.BItem _v_) {
        _Item.setValue(_v_);
    }

    @Override
    public demo.Game.BItemReadOnly getItemReadOnly() {
        return _Item.getValue();
    }

    @Override
    public long getPrice() {
        if (!isManaged())
            return _Price;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Price;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Price;
    }

    public void setPrice(long _v_) {
        if (!isManaged()) {
            _Price = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_Price, _v_));
    }

    @Override
    public int getShardId() {
        if (!isManaged())
            return _ShardId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ShardId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _ShardId;
    }

    public void setShardId(int _v_) {
        if (!isManaged()) {
            _ShardId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_ShardId, _v_));
    }

    @Override
    public long getCreateTimeMs() {
        if (!isManaged())
            return _CreateTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _CreateTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _CreateTimeMs;
    }

    public void setCreateTimeMs(long _v_) {
        if (!isManaged()) {
            _CreateTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 6, vh_CreateTimeMs, _v_));
    }

    @Override
    public long getExpireTimeMs() {
        if (!isManaged())
            return _ExpireTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpireTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _ExpireTimeMs;
    }

    public void setExpireTimeMs(long _v_) {
        if (!isManaged()) {
            _ExpireTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 7, vh_ExpireTimeMs, _v_));
    }

    @Override
    public int getStatus() {
        if (!isManaged())
            return _Status;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Status;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 8);
        return log != null ? log.value : _Status;
    }

    public void setStatus(int _v_) {
        if (!isManaged()) {
            _Status = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 8, vh_Status, _v_));
    }

    @Override
    public String getTimerId() {
        if (!isManaged())
            return _TimerId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TimerId;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 9);
        return log != null ? log.stringValue() : _TimerId;
    }

    public void setTimerId(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _TimerId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 9, vh_TimerId, _v_));
    }

    public BAuctionOrder() {
        _Item = new Zeze.Transaction.Collections.CollOne<>(3, new demo.Game.BItem(), demo.Game.BItem::new);
        _TimerId = "";
    }

    public BAuctionOrder(long _OrderId_, long _SellerId_, long _Price_, int _ShardId_, long _CreateTimeMs_, long _ExpireTimeMs_, int _Status_, @Nullable String _TimerId_) {
        _OrderId = _OrderId_;
        _SellerId = _SellerId_;
        _Item = new Zeze.Transaction.Collections.CollOne<>(3, new demo.Game.BItem(), demo.Game.BItem::new);
        _Price = _Price_;
        _ShardId = _ShardId_;
        _CreateTimeMs = _CreateTimeMs_;
        _ExpireTimeMs = _ExpireTimeMs_;
        _Status = _Status_;
        if (_TimerId_ == null)
            _TimerId_ = "";
        _TimerId = _TimerId_;
    }

    @Override
    public void reset() {
        setOrderId(0);
        setSellerId(0);
        _Item.reset();
        setPrice(0);
        setShardId(0);
        setCreateTimeMs(0);
        setExpireTimeMs(0);
        setStatus(0);
        setTimerId("");
        _unknown_ = null;
    }

    public void assign(BAuctionOrder _o_) {
        if (_o_ == this)
            return;
        setOrderId(_o_.getOrderId());
        setSellerId(_o_.getSellerId());
        _Item.assign(_o_._Item);
        setPrice(_o_.getPrice());
        setShardId(_o_.getShardId());
        setCreateTimeMs(_o_.getCreateTimeMs());
        setExpireTimeMs(_o_.getExpireTimeMs());
        setStatus(_o_.getStatus());
        setTimerId(_o_.getTimerId());
        _unknown_ = _o_._unknown_;
    }

    private BAuctionOrder(BAuctionOrder _o_) {
        setOrderId(_o_.getOrderId());
        setSellerId(_o_.getSellerId());
        _Item = new Zeze.Transaction.Collections.CollOne<>(3, _o_._Item.getValue().copy(), demo.Game.BItem::new);
        setPrice(_o_.getPrice());
        setShardId(_o_.getShardId());
        setCreateTimeMs(_o_.getCreateTimeMs());
        setExpireTimeMs(_o_.getExpireTimeMs());
        setStatus(_o_.getStatus());
        setTimerId(_o_.getTimerId());
        _unknown_ = _o_._unknown_;
    }

    public BAuctionOrder copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAuctionOrder copy() {
        return new BAuctionOrder(this);
    }

    public static void swap(BAuctionOrder _a_, BAuctionOrder _b_) {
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
        _s_.append("demo.Game.BAuctionOrder: {\n");
        _s_.append(_i1_).append("OrderId=").append(getOrderId()).append(",\n");
        _s_.append(_i1_).append("SellerId=").append(getSellerId()).append(",\n");
        _s_.append(_i1_).append("Item=");
        _Item.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("Price=").append(getPrice()).append(",\n");
        _s_.append(_i1_).append("ShardId=").append(getShardId()).append(",\n");
        _s_.append(_i1_).append("CreateTimeMs=").append(getCreateTimeMs()).append(",\n");
        _s_.append(_i1_).append("ExpireTimeMs=").append(getExpireTimeMs()).append(",\n");
        _s_.append(_i1_).append("Status=").append(getStatus()).append(",\n");
        _s_.append(_i1_).append("TimerId=").append(getTimerId()).append('\n');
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
            long _x_ = getOrderId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSellerId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 3, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Item.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            long _x_ = getPrice();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getShardId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getCreateTimeMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getExpireTimeMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getStatus();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getTimerId();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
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
            setOrderId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setOrderId(0);
        if (_i_ == 2) {
            setSellerId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSellerId(0);
        if (_i_ == 3) {
            _o_.ReadBean(_Item, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(getItem());
        if (_i_ == 4) {
            setPrice(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPrice(0);
        if (_i_ == 5) {
            setShardId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setShardId(0);
        if (_i_ == 6) {
            setCreateTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCreateTimeMs(0);
        if (_i_ == 7) {
            setExpireTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpireTimeMs(0);
        if (_i_ == 8) {
            setStatus(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setStatus(0);
        if (_i_ == 9) {
            setTimerId(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTimerId("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAuctionOrder))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAuctionOrder)_o_;
        if (getOrderId() != _b_.getOrderId())
            return false;
        if (getSellerId() != _b_.getSellerId())
            return false;
        if (!_Item.equals(_b_._Item))
            return false;
        if (getPrice() != _b_.getPrice())
            return false;
        if (getShardId() != _b_.getShardId())
            return false;
        if (getCreateTimeMs() != _b_.getCreateTimeMs())
            return false;
        if (getExpireTimeMs() != _b_.getExpireTimeMs())
            return false;
        if (getStatus() != _b_.getStatus())
            return false;
        if (!getTimerId().equals(_b_.getTimerId()))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Item.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Item.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getOrderId() < 0)
            return true;
        if (getSellerId() < 0)
            return true;
        if (_Item.negativeCheck())
            return true;
        if (getPrice() < 0)
            return true;
        if (getShardId() < 0)
            return true;
        if (getCreateTimeMs() < 0)
            return true;
        if (getExpireTimeMs() < 0)
            return true;
        if (getStatus() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _OrderId = _o_.ReadLong(_t_); return true;
        case 2: _SellerId = _o_.ReadLong(_t_); return true;
        case 3: _Item.applyDelta(_t_, _o_); return true;
        case 4: _Price = _o_.ReadLong(_t_); return true;
        case 5: _ShardId = _o_.ReadInt(_t_); return true;
        case 6: _CreateTimeMs = _o_.ReadLong(_t_); return true;
        case 7: _ExpireTimeMs = _o_.ReadLong(_t_); return true;
        case 8: _Status = _o_.ReadInt(_t_); return true;
        case 9: _TimerId = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setOrderId(_r_.getLong(_pn_ + "OrderId"));
        setSellerId(_r_.getLong(_pn_ + "SellerId"));
        _p_.add("Item");
        _Item.decodeResultSet(_p_, _r_);
        _p_.removeLast();
        setPrice(_r_.getLong(_pn_ + "Price"));
        setShardId(_r_.getInt(_pn_ + "ShardId"));
        setCreateTimeMs(_r_.getLong(_pn_ + "CreateTimeMs"));
        setExpireTimeMs(_r_.getLong(_pn_ + "ExpireTimeMs"));
        setStatus(_r_.getInt(_pn_ + "Status"));
        setTimerId(_r_.getString(_pn_ + "TimerId"));
        if (getTimerId() == null)
            setTimerId("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "OrderId", getOrderId());
        _s_.appendLong(_pn_ + "SellerId", getSellerId());
        _p_.add("Item");
        _Item.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
        _s_.appendLong(_pn_ + "Price", getPrice());
        _s_.appendInt(_pn_ + "ShardId", getShardId());
        _s_.appendLong(_pn_ + "CreateTimeMs", getCreateTimeMs());
        _s_.appendLong(_pn_ + "ExpireTimeMs", getExpireTimeMs());
        _s_.appendInt(_pn_ + "Status", getStatus());
        _s_.appendString(_pn_ + "TimerId", getTimerId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "OrderId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "SellerId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Item", "demo.Game.BItem", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Price", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ShardId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "CreateTimeMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "ExpireTimeMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "Status", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "TimerId", "string", "", ""));
        return _v_;
    }
}

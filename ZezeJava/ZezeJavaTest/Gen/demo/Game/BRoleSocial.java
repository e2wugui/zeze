// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BRoleSocial extends Zeze.Transaction.Bean implements BRoleSocialReadOnly {
    public static final long TYPEID = -8297684941194820763L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BRoleSocial.class, TYPEID, BRoleSocial::new)
            .map(1, "Friends", "long", BFriendInfo.class)
            .set(2, "Blocked", "long")
            .list(3, "RecentPartners", "long")
            .field(4, "MailCount", "int")
            .field(5, "Signature", "string")
            .build();

    private final Zeze.Transaction.Collections.PMap2<Long, demo.Game.BFriendInfo> _Friends;
    private static final Zeze.Transaction.Collections.Map2Meta<Long, demo.Game.BFriendInfo> meta2_Friends
            = Zeze.Transaction.Collections.Map2Meta.get(Long.class, demo.Game.BFriendInfo.class);

    private final Zeze.Transaction.Collections.PSet1<Long> _Blocked;
    private static final Zeze.Transaction.Collections.Set1Meta<Long> meta1_Blocked
            = Zeze.Transaction.Collections.Set1Meta.get(Long.class);

    private final Zeze.Transaction.Collections.PList1<Long> _RecentPartners;
    private static final Zeze.Transaction.Collections.List1Meta<Long> meta1_RecentPartners
            = Zeze.Transaction.Collections.List1Meta.get(Long.class);

    private int _MailCount;
    private String _Signature;

    private static final java.lang.invoke.VarHandle vh_MailCount;
    private static final java.lang.invoke.VarHandle vh_Signature;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_MailCount = _l_.findVarHandle(BRoleSocial.class, "_MailCount", int.class);
            vh_Signature = _l_.findVarHandle(BRoleSocial.class, "_Signature", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    public Zeze.Transaction.Collections.PMap2<Long, demo.Game.BFriendInfo> getFriends() {
        return _Friends;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Long, demo.Game.BFriendInfo, demo.Game.BFriendInfoReadOnly> getFriendsReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Friends);
    }

    public Zeze.Transaction.Collections.PSet1<Long> getBlocked() {
        return _Blocked;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Long> getBlockedReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_Blocked);
    }

    public Zeze.Transaction.Collections.PList1<Long> getRecentPartners() {
        return _RecentPartners;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<Long> getRecentPartnersReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_RecentPartners);
    }

    @Override
    public int getMailCount() {
        if (!isManaged())
            return _MailCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _MailCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _MailCount;
    }

    public void setMailCount(int _v_) {
        if (!isManaged()) {
            _MailCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_MailCount, _v_));
    }

    @Override
    public String getSignature() {
        if (!isManaged())
            return _Signature;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Signature;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 5);
        return log != null ? log.stringValue() : _Signature;
    }

    public void setSignature(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Signature = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 5, vh_Signature, _v_));
    }

    public BRoleSocial() {
        _Friends = new Zeze.Transaction.Collections.PMap2<>(1, meta2_Friends);
        _Blocked = new Zeze.Transaction.Collections.PSet1<>(2, meta1_Blocked);
        _RecentPartners = new Zeze.Transaction.Collections.PList1<>(3, meta1_RecentPartners);
        _Signature = "";
    }

    public BRoleSocial(int _MailCount_, @Nullable String _Signature_) {
        _Friends = new Zeze.Transaction.Collections.PMap2<>(1, meta2_Friends);
        _Blocked = new Zeze.Transaction.Collections.PSet1<>(2, meta1_Blocked);
        _RecentPartners = new Zeze.Transaction.Collections.PList1<>(3, meta1_RecentPartners);
        _MailCount = _MailCount_;
        if (_Signature_ == null)
            _Signature_ = "";
        _Signature = _Signature_;
    }

    @Override
    public void reset() {
        _Friends.clear();
        _Blocked.clear();
        _RecentPartners.clear();
        setMailCount(0);
        setSignature("");
        _unknown_ = null;
    }

    public void assign(BRoleSocial _o_) {
        if (_o_ == this)
            return;
        _Friends.assign(_o_._Friends);
        _Blocked.assign(_o_._Blocked);
        _RecentPartners.assign(_o_._RecentPartners);
        setMailCount(_o_.getMailCount());
        setSignature(_o_.getSignature());
        _unknown_ = _o_._unknown_;
    }

    public BRoleSocial copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BRoleSocial copy() {
        var _c_ = new BRoleSocial();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BRoleSocial _a_, BRoleSocial _b_) {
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
        _s_.append("demo.Game.BRoleSocial: {\n");
        _s_.append(_i1_).append("Friends={");
        if (!_Friends.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Friends.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Friends.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=");
                _e_.getValue().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Blocked={");
        if (!_Blocked.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Blocked) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Blocked.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("RecentPartners=[");
        if (!_RecentPartners.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _RecentPartners) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_RecentPartners.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("MailCount=").append(getMailCount()).append(",\n");
        _s_.append(_i1_).append("Signature=").append(getSignature()).append('\n');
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
            var _x_ = _Friends.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _Blocked.getSet();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                _x_.forEach(_v_ -> {
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            var _x_ = _RecentPartners.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                Zeze.Collections.Persistents.forEach(_x_, _o_, ByteBuffer::WriteLong);
            }
        }
        {
            int _x_ = getMailCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getSignature();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.BYTES);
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
            var _x_ = _Friends;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadLong(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BFriendInfo(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Friends.clear();
        if (_i_ == 2) {
            var _x_ = _Blocked;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadLong(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Blocked.clear();
        if (_i_ == 3) {
            var _x_ = _RecentPartners;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadLong(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _RecentPartners.clear();
        if (_i_ == 4) {
            setMailCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMailCount(0);
        if (_i_ == 5) {
            setSignature(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSignature("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BRoleSocial))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BRoleSocial)_o_;
        if (!_Friends.equals(_b_._Friends))
            return false;
        if (!_Blocked.equals(_b_._Blocked))
            return false;
        if (!_RecentPartners.equals(_b_._RecentPartners))
            return false;
        if (getMailCount() != _b_.getMailCount())
            return false;
        if (!getSignature().equals(_b_.getSignature()))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Friends.initRootInfo(_r_, this);
        _Blocked.initRootInfo(_r_, this);
        _RecentPartners.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Friends.initRootInfoWithRedo(_r_, this);
        _Blocked.initRootInfoWithRedo(_r_, this);
        _RecentPartners.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _Friends.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Blocked) {
            if (_v_ < 0)
                return true;
        }
        for (var _v_ : _RecentPartners) {
            if (_v_ < 0)
                return true;
        }
        if (getMailCount() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Friends.applyDelta(_t_, _o_); return true;
        case 2: _Blocked.applyDelta(_t_, _o_); return true;
        case 3: _RecentPartners.applyDelta(_t_, _o_); return true;
        case 4: _MailCount = _o_.ReadInt(_t_); return true;
        case 5: _Signature = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonMap(this, "Friends", _Friends, _r_.getString(_pn_ + "Friends"));
        Zeze.Serialize.Helper.decodeJsonSet(_Blocked, Long.class, _r_.getString(_pn_ + "Blocked"));
        Zeze.Serialize.Helper.decodeJsonList(_RecentPartners, Long.class, _r_.getString(_pn_ + "RecentPartners"));
        setMailCount(_r_.getInt(_pn_ + "MailCount"));
        setSignature(_r_.getString(_pn_ + "Signature"));
        if (getSignature() == null)
            setSignature("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Friends", Zeze.Serialize.Helper.encodeJson(_Friends));
        _s_.appendString(_pn_ + "Blocked", Zeze.Serialize.Helper.encodeJson(_Blocked));
        _s_.appendString(_pn_ + "RecentPartners", Zeze.Serialize.Helper.encodeJson(_RecentPartners));
        _s_.appendInt(_pn_ + "MailCount", getMailCount());
        _s_.appendString(_pn_ + "Signature", getSignature());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Friends", "map", "long", "demo.Game.BFriendInfo"));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Blocked", "set", "", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "RecentPartners", "list", "", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "MailCount", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "Signature", "string", "", ""));
        return _v_;
    }
}

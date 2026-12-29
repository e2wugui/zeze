// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BGuild extends Zeze.Transaction.Bean implements BGuildReadOnly {
    public static final long TYPEID = -3150818194112447803L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BGuild.class, TYPEID, BGuild::new)
            .field(1, "GuildId", "long")
            .field(2, "Name", "string")
            .field(3, "Level", "int")
            .field(4, "Fund", "long")
            .field(5, "Notice", "string")
            .map(6, "Members", "long", BGuildMember.class)
            .map(7, "Warehouse", "int", BItem.class)
            .list(8, "RecentLogs", BLogEntry.class)
            .field(9, "SignInCount", "long")
            .set(10, "MemberSet", "long")
            .build();

    private long _GuildId;
    private String _Name;
    private int _Level;
    private long _Fund;
    private String _Notice;
    private final Zeze.Transaction.Collections.PMap2<Long, demo.Game.BGuildMember> _Members;
    private static final Zeze.Transaction.Collections.Map2Meta<Long, demo.Game.BGuildMember> meta2_Members
            = Zeze.Transaction.Collections.Map2Meta.get(Long.class, demo.Game.BGuildMember.class);

    private final Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> _Warehouse;
    private static final Zeze.Transaction.Collections.Map2Meta<Integer, demo.Game.BItem> meta2_Warehouse
            = Zeze.Transaction.Collections.Map2Meta.get(Integer.class, demo.Game.BItem.class);

    private final Zeze.Transaction.Collections.PList2<demo.Game.BLogEntry> _RecentLogs;
    private static final Zeze.Transaction.Collections.List2Meta<demo.Game.BLogEntry> meta1_RecentLogs
            = Zeze.Transaction.Collections.List2Meta.get(demo.Game.BLogEntry.class);

    private long _SignInCount;
    private final Zeze.Transaction.Collections.PSet1<Long> _MemberSet;
    private static final Zeze.Transaction.Collections.Set1Meta<Long> meta1_MemberSet
            = Zeze.Transaction.Collections.Set1Meta.get(Long.class);

    private static final java.lang.invoke.VarHandle vh_GuildId;
    private static final java.lang.invoke.VarHandle vh_Name;
    private static final java.lang.invoke.VarHandle vh_Level;
    private static final java.lang.invoke.VarHandle vh_Fund;
    private static final java.lang.invoke.VarHandle vh_Notice;
    private static final java.lang.invoke.VarHandle vh_SignInCount;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_GuildId = _l_.findVarHandle(BGuild.class, "_GuildId", long.class);
            vh_Name = _l_.findVarHandle(BGuild.class, "_Name", String.class);
            vh_Level = _l_.findVarHandle(BGuild.class, "_Level", int.class);
            vh_Fund = _l_.findVarHandle(BGuild.class, "_Fund", long.class);
            vh_Notice = _l_.findVarHandle(BGuild.class, "_Notice", String.class);
            vh_SignInCount = _l_.findVarHandle(BGuild.class, "_SignInCount", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getGuildId() {
        if (!isManaged())
            return _GuildId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _GuildId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _GuildId;
    }

    public void setGuildId(long _v_) {
        if (!isManaged()) {
            _GuildId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_GuildId, _v_));
    }

    @Override
    public String getName() {
        if (!isManaged())
            return _Name;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Name;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _Name;
    }

    public void setName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Name = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_Name, _v_));
    }

    @Override
    public int getLevel() {
        if (!isManaged())
            return _Level;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Level;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Level;
    }

    public void setLevel(int _v_) {
        if (!isManaged()) {
            _Level = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_Level, _v_));
    }

    @Override
    public long getFund() {
        if (!isManaged())
            return _Fund;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Fund;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Fund;
    }

    public void setFund(long _v_) {
        if (!isManaged()) {
            _Fund = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_Fund, _v_));
    }

    @Override
    public String getNotice() {
        if (!isManaged())
            return _Notice;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Notice;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 5);
        return log != null ? log.stringValue() : _Notice;
    }

    public void setNotice(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Notice = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 5, vh_Notice, _v_));
    }

    public Zeze.Transaction.Collections.PMap2<Long, demo.Game.BGuildMember> getMembers() {
        return _Members;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Long, demo.Game.BGuildMember, demo.Game.BGuildMemberReadOnly> getMembersReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Members);
    }

    public Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> getWarehouse() {
        return _Warehouse;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BItem, demo.Game.BItemReadOnly> getWarehouseReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Warehouse);
    }

    public Zeze.Transaction.Collections.PList2<demo.Game.BLogEntry> getRecentLogs() {
        return _RecentLogs;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BLogEntry, demo.Game.BLogEntryReadOnly> getRecentLogsReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_RecentLogs);
    }

    @Override
    public long getSignInCount() {
        if (!isManaged())
            return _SignInCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SignInCount;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 9);
        return log != null ? log.value : _SignInCount;
    }

    public void setSignInCount(long _v_) {
        if (!isManaged()) {
            _SignInCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 9, vh_SignInCount, _v_));
    }

    public Zeze.Transaction.Collections.PSet1<Long> getMemberSet() {
        return _MemberSet;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Long> getMemberSetReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_MemberSet);
    }

    public BGuild() {
        _Name = "";
        _Notice = "";
        _Members = new Zeze.Transaction.Collections.PMap2<>(6, meta2_Members);
        _Warehouse = new Zeze.Transaction.Collections.PMap2<>(7, meta2_Warehouse);
        _RecentLogs = new Zeze.Transaction.Collections.PList2<>(8, meta1_RecentLogs);
        _MemberSet = new Zeze.Transaction.Collections.PSet1<>(10, meta1_MemberSet);
    }

    public BGuild(long _GuildId_, @Nullable String _Name_, int _Level_, long _Fund_, @Nullable String _Notice_, long _SignInCount_) {
        _GuildId = _GuildId_;
        if (_Name_ == null)
            _Name_ = "";
        _Name = _Name_;
        _Level = _Level_;
        _Fund = _Fund_;
        if (_Notice_ == null)
            _Notice_ = "";
        _Notice = _Notice_;
        _Members = new Zeze.Transaction.Collections.PMap2<>(6, meta2_Members);
        _Warehouse = new Zeze.Transaction.Collections.PMap2<>(7, meta2_Warehouse);
        _RecentLogs = new Zeze.Transaction.Collections.PList2<>(8, meta1_RecentLogs);
        _SignInCount = _SignInCount_;
        _MemberSet = new Zeze.Transaction.Collections.PSet1<>(10, meta1_MemberSet);
    }

    @Override
    public void reset() {
        setGuildId(0);
        setName("");
        setLevel(0);
        setFund(0);
        setNotice("");
        _Members.clear();
        _Warehouse.clear();
        _RecentLogs.clear();
        setSignInCount(0);
        _MemberSet.clear();
        _unknown_ = null;
    }

    public void assign(BGuild _o_) {
        if (_o_ == this)
            return;
        setGuildId(_o_.getGuildId());
        setName(_o_.getName());
        setLevel(_o_.getLevel());
        setFund(_o_.getFund());
        setNotice(_o_.getNotice());
        _Members.assign(_o_._Members);
        _Warehouse.assign(_o_._Warehouse);
        _RecentLogs.assign(_o_._RecentLogs);
        setSignInCount(_o_.getSignInCount());
        _MemberSet.assign(_o_._MemberSet);
        _unknown_ = _o_._unknown_;
    }

    public BGuild copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BGuild copy() {
        var _c_ = new BGuild();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BGuild _a_, BGuild _b_) {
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
        _s_.append("demo.Game.BGuild: {\n");
        _s_.append(_i1_).append("GuildId=").append(getGuildId()).append(",\n");
        _s_.append(_i1_).append("Name=").append(getName()).append(",\n");
        _s_.append(_i1_).append("Level=").append(getLevel()).append(",\n");
        _s_.append(_i1_).append("Fund=").append(getFund()).append(",\n");
        _s_.append(_i1_).append("Notice=").append(getNotice()).append(",\n");
        _s_.append(_i1_).append("Members={");
        if (!_Members.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Members.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Members.size()).append("]\n");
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
        _s_.append(_i1_).append("Warehouse={");
        if (!_Warehouse.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Warehouse.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Warehouse.size()).append("]\n");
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
        _s_.append(_i1_).append("RecentLogs=[");
        if (!_RecentLogs.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _RecentLogs) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_RecentLogs.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("SignInCount=").append(getSignInCount()).append(",\n");
        _s_.append(_i1_).append("MemberSet={");
        if (!_MemberSet.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _MemberSet) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_MemberSet.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("}\n");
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
            long _x_ = getGuildId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = getLevel();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getFund();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getNotice();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _Members.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _Warehouse.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _RecentLogs.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
            }
        }
        {
            long _x_ = getSignInCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = _MemberSet.getSet();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 10, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                _x_.forEach(_v_ -> {
                    _o_.WriteLong(_v_);
                });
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
            setGuildId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setGuildId(0);
        if (_i_ == 2) {
            setName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setName("");
        if (_i_ == 3) {
            setLevel(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLevel(0);
        if (_i_ == 4) {
            setFund(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setFund(0);
        if (_i_ == 5) {
            setNotice(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setNotice("");
        if (_i_ == 6) {
            var _x_ = _Members;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadLong(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BGuildMember(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Members.clear();
        if (_i_ == 7) {
            var _x_ = _Warehouse;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BItem(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Warehouse.clear();
        if (_i_ == 8) {
            var _x_ = _RecentLogs;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new demo.Game.BLogEntry(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _RecentLogs.clear();
        if (_i_ == 9) {
            setSignInCount(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSignInCount(0);
        if (_i_ == 10) {
            var _x_ = _MemberSet;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadLong(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _MemberSet.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGuild))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGuild)_o_;
        if (getGuildId() != _b_.getGuildId())
            return false;
        if (!getName().equals(_b_.getName()))
            return false;
        if (getLevel() != _b_.getLevel())
            return false;
        if (getFund() != _b_.getFund())
            return false;
        if (!getNotice().equals(_b_.getNotice()))
            return false;
        if (!_Members.equals(_b_._Members))
            return false;
        if (!_Warehouse.equals(_b_._Warehouse))
            return false;
        if (!_RecentLogs.equals(_b_._RecentLogs))
            return false;
        if (getSignInCount() != _b_.getSignInCount())
            return false;
        if (!_MemberSet.equals(_b_._MemberSet))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Members.initRootInfo(_r_, this);
        _Warehouse.initRootInfo(_r_, this);
        _RecentLogs.initRootInfo(_r_, this);
        _MemberSet.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Members.initRootInfoWithRedo(_r_, this);
        _Warehouse.initRootInfoWithRedo(_r_, this);
        _RecentLogs.initRootInfoWithRedo(_r_, this);
        _MemberSet.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getGuildId() < 0)
            return true;
        if (getLevel() < 0)
            return true;
        if (getFund() < 0)
            return true;
        for (var _v_ : _Members.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Warehouse.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _RecentLogs) {
            if (_v_.negativeCheck())
                return true;
        }
        if (getSignInCount() < 0)
            return true;
        for (var _v_ : _MemberSet) {
            if (_v_ < 0)
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _GuildId = _o_.ReadLong(_t_); return true;
        case 2: _Name = _o_.ReadString(_t_); return true;
        case 3: _Level = _o_.ReadInt(_t_); return true;
        case 4: _Fund = _o_.ReadLong(_t_); return true;
        case 5: _Notice = _o_.ReadString(_t_); return true;
        case 6: _Members.applyDelta(_t_, _o_); return true;
        case 7: _Warehouse.applyDelta(_t_, _o_); return true;
        case 8: _RecentLogs.applyDelta(_t_, _o_); return true;
        case 9: _SignInCount = _o_.ReadLong(_t_); return true;
        case 10: _MemberSet.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setGuildId(_r_.getLong(_pn_ + "GuildId"));
        setName(_r_.getString(_pn_ + "Name"));
        if (getName() == null)
            setName("");
        setLevel(_r_.getInt(_pn_ + "Level"));
        setFund(_r_.getLong(_pn_ + "Fund"));
        setNotice(_r_.getString(_pn_ + "Notice"));
        if (getNotice() == null)
            setNotice("");
        Zeze.Serialize.Helper.decodeJsonMap(this, "Members", _Members, _r_.getString(_pn_ + "Members"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Warehouse", _Warehouse, _r_.getString(_pn_ + "Warehouse"));
        Zeze.Serialize.Helper.decodeJsonList(_RecentLogs, demo.Game.BLogEntry.class, _r_.getString(_pn_ + "RecentLogs"));
        setSignInCount(_r_.getLong(_pn_ + "SignInCount"));
        Zeze.Serialize.Helper.decodeJsonSet(_MemberSet, Long.class, _r_.getString(_pn_ + "MemberSet"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "GuildId", getGuildId());
        _s_.appendString(_pn_ + "Name", getName());
        _s_.appendInt(_pn_ + "Level", getLevel());
        _s_.appendLong(_pn_ + "Fund", getFund());
        _s_.appendString(_pn_ + "Notice", getNotice());
        _s_.appendString(_pn_ + "Members", Zeze.Serialize.Helper.encodeJson(_Members));
        _s_.appendString(_pn_ + "Warehouse", Zeze.Serialize.Helper.encodeJson(_Warehouse));
        _s_.appendString(_pn_ + "RecentLogs", Zeze.Serialize.Helper.encodeJson(_RecentLogs));
        _s_.appendLong(_pn_ + "SignInCount", getSignInCount());
        _s_.appendString(_pn_ + "MemberSet", Zeze.Serialize.Helper.encodeJson(_MemberSet));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "GuildId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Name", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Level", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Fund", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "Notice", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Members", "map", "long", "demo.Game.BGuildMember"));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "Warehouse", "map", "int", "demo.Game.BItem"));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "RecentLogs", "list", "", "demo.Game.BLogEntry"));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "SignInCount", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(10, "MemberSet", "set", "", "long"));
        return _v_;
    }
}

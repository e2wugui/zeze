// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BRoleQuest extends Zeze.Transaction.Bean implements BRoleQuestReadOnly {
    public static final long TYPEID = -6497535183623744436L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BRoleQuest.class, TYPEID, BRoleQuest::new)
            .map(1, "ActiveQuests", "int", BQuestState.class)
            .set(2, "CompletedQuests", "int")
            .list(3, "Tracks", "long")
            .list(4, "AuditLog", BLogEntry.class)
            .field(5, "DailyScore", "int")
            .field(6, "WorldBossContrib", "long")
            .build();

    private final Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BQuestState> _ActiveQuests;
    private static final Zeze.Transaction.Collections.Map2Meta<Integer, demo.Game.BQuestState> meta2_ActiveQuests
            = Zeze.Transaction.Collections.Map2Meta.get(Integer.class, demo.Game.BQuestState.class);

    private final Zeze.Transaction.Collections.PSet1<Integer> _CompletedQuests;
    private static final Zeze.Transaction.Collections.Set1Meta<Integer> meta1_CompletedQuests
            = Zeze.Transaction.Collections.Set1Meta.get(Integer.class);

    private final Zeze.Transaction.Collections.PList1<Long> _Tracks;
    private static final Zeze.Transaction.Collections.List1Meta<Long> meta1_Tracks
            = Zeze.Transaction.Collections.List1Meta.get(Long.class);

    private final Zeze.Transaction.Collections.PList2<demo.Game.BLogEntry> _AuditLog;
    private static final Zeze.Transaction.Collections.List2Meta<demo.Game.BLogEntry> meta1_AuditLog
            = Zeze.Transaction.Collections.List2Meta.get(demo.Game.BLogEntry.class);

    private int _DailyScore;
    private long _WorldBossContrib;

    private static final java.lang.invoke.VarHandle vh_DailyScore;
    private static final java.lang.invoke.VarHandle vh_WorldBossContrib;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_DailyScore = _l_.findVarHandle(BRoleQuest.class, "_DailyScore", int.class);
            vh_WorldBossContrib = _l_.findVarHandle(BRoleQuest.class, "_WorldBossContrib", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    public Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BQuestState> getActiveQuests() {
        return _ActiveQuests;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BQuestState, demo.Game.BQuestStateReadOnly> getActiveQuestsReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_ActiveQuests);
    }

    public Zeze.Transaction.Collections.PSet1<Integer> getCompletedQuests() {
        return _CompletedQuests;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Integer> getCompletedQuestsReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_CompletedQuests);
    }

    public Zeze.Transaction.Collections.PList1<Long> getTracks() {
        return _Tracks;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<Long> getTracksReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_Tracks);
    }

    public Zeze.Transaction.Collections.PList2<demo.Game.BLogEntry> getAuditLog() {
        return _AuditLog;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BLogEntry, demo.Game.BLogEntryReadOnly> getAuditLogReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_AuditLog);
    }

    @Override
    public int getDailyScore() {
        if (!isManaged())
            return _DailyScore;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DailyScore;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _DailyScore;
    }

    public void setDailyScore(int _v_) {
        if (!isManaged()) {
            _DailyScore = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_DailyScore, _v_));
    }

    @Override
    public long getWorldBossContrib() {
        if (!isManaged())
            return _WorldBossContrib;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _WorldBossContrib;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _WorldBossContrib;
    }

    public void setWorldBossContrib(long _v_) {
        if (!isManaged()) {
            _WorldBossContrib = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 6, vh_WorldBossContrib, _v_));
    }

    public BRoleQuest() {
        _ActiveQuests = new Zeze.Transaction.Collections.PMap2<>(1, meta2_ActiveQuests);
        _CompletedQuests = new Zeze.Transaction.Collections.PSet1<>(2, meta1_CompletedQuests);
        _Tracks = new Zeze.Transaction.Collections.PList1<>(3, meta1_Tracks);
        _AuditLog = new Zeze.Transaction.Collections.PList2<>(4, meta1_AuditLog);
    }

    public BRoleQuest(int _DailyScore_, long _WorldBossContrib_) {
        _ActiveQuests = new Zeze.Transaction.Collections.PMap2<>(1, meta2_ActiveQuests);
        _CompletedQuests = new Zeze.Transaction.Collections.PSet1<>(2, meta1_CompletedQuests);
        _Tracks = new Zeze.Transaction.Collections.PList1<>(3, meta1_Tracks);
        _AuditLog = new Zeze.Transaction.Collections.PList2<>(4, meta1_AuditLog);
        _DailyScore = _DailyScore_;
        _WorldBossContrib = _WorldBossContrib_;
    }

    @Override
    public void reset() {
        _ActiveQuests.clear();
        _CompletedQuests.clear();
        _Tracks.clear();
        _AuditLog.clear();
        setDailyScore(0);
        setWorldBossContrib(0);
        _unknown_ = null;
    }

    public void assign(BRoleQuest _o_) {
        if (_o_ == this)
            return;
        _ActiveQuests.assign(_o_._ActiveQuests);
        _CompletedQuests.assign(_o_._CompletedQuests);
        _Tracks.assign(_o_._Tracks);
        _AuditLog.assign(_o_._AuditLog);
        setDailyScore(_o_.getDailyScore());
        setWorldBossContrib(_o_.getWorldBossContrib());
        _unknown_ = _o_._unknown_;
    }

    public BRoleQuest copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BRoleQuest copy() {
        var _c_ = new BRoleQuest();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BRoleQuest _a_, BRoleQuest _b_) {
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
        _s_.append("demo.Game.BRoleQuest: {\n");
        _s_.append(_i1_).append("ActiveQuests={");
        if (!_ActiveQuests.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _ActiveQuests.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_ActiveQuests.size()).append("]\n");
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
        _s_.append(_i1_).append("CompletedQuests={");
        if (!_CompletedQuests.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _CompletedQuests) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_CompletedQuests.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Tracks=[");
        if (!_Tracks.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Tracks) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Tracks.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("AuditLog=[");
        if (!_AuditLog.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _AuditLog) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_AuditLog.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("DailyScore=").append(getDailyScore()).append(",\n");
        _s_.append(_i1_).append("WorldBossContrib=").append(getWorldBossContrib()).append('\n');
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
            var _x_ = _ActiveQuests.getMap();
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
            var _x_ = _CompletedQuests.getSet();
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
            var _x_ = _Tracks.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                Zeze.Collections.Persistents.forEach(_x_, _o_, ByteBuffer::WriteLong);
            }
        }
        {
            var _x_ = _AuditLog.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
            }
        }
        {
            int _x_ = getDailyScore();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getWorldBossContrib();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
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
            var _x_ = _ActiveQuests;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BQuestState(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ActiveQuests.clear();
        if (_i_ == 2) {
            var _x_ = _CompletedQuests;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadInt(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _CompletedQuests.clear();
        if (_i_ == 3) {
            var _x_ = _Tracks;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadLong(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Tracks.clear();
        if (_i_ == 4) {
            var _x_ = _AuditLog;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new demo.Game.BLogEntry(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _AuditLog.clear();
        if (_i_ == 5) {
            setDailyScore(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDailyScore(0);
        if (_i_ == 6) {
            setWorldBossContrib(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setWorldBossContrib(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BRoleQuest))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BRoleQuest)_o_;
        if (!_ActiveQuests.equals(_b_._ActiveQuests))
            return false;
        if (!_CompletedQuests.equals(_b_._CompletedQuests))
            return false;
        if (!_Tracks.equals(_b_._Tracks))
            return false;
        if (!_AuditLog.equals(_b_._AuditLog))
            return false;
        if (getDailyScore() != _b_.getDailyScore())
            return false;
        if (getWorldBossContrib() != _b_.getWorldBossContrib())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _ActiveQuests.initRootInfo(_r_, this);
        _CompletedQuests.initRootInfo(_r_, this);
        _Tracks.initRootInfo(_r_, this);
        _AuditLog.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _ActiveQuests.initRootInfoWithRedo(_r_, this);
        _CompletedQuests.initRootInfoWithRedo(_r_, this);
        _Tracks.initRootInfoWithRedo(_r_, this);
        _AuditLog.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _ActiveQuests.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _CompletedQuests) {
            if (_v_ < 0)
                return true;
        }
        for (var _v_ : _Tracks) {
            if (_v_ < 0)
                return true;
        }
        for (var _v_ : _AuditLog) {
            if (_v_.negativeCheck())
                return true;
        }
        if (getDailyScore() < 0)
            return true;
        if (getWorldBossContrib() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ActiveQuests.applyDelta(_t_, _o_); return true;
        case 2: _CompletedQuests.applyDelta(_t_, _o_); return true;
        case 3: _Tracks.applyDelta(_t_, _o_); return true;
        case 4: _AuditLog.applyDelta(_t_, _o_); return true;
        case 5: _DailyScore = _o_.ReadInt(_t_); return true;
        case 6: _WorldBossContrib = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonMap(this, "ActiveQuests", _ActiveQuests, _r_.getString(_pn_ + "ActiveQuests"));
        Zeze.Serialize.Helper.decodeJsonSet(_CompletedQuests, Integer.class, _r_.getString(_pn_ + "CompletedQuests"));
        Zeze.Serialize.Helper.decodeJsonList(_Tracks, Long.class, _r_.getString(_pn_ + "Tracks"));
        Zeze.Serialize.Helper.decodeJsonList(_AuditLog, demo.Game.BLogEntry.class, _r_.getString(_pn_ + "AuditLog"));
        setDailyScore(_r_.getInt(_pn_ + "DailyScore"));
        setWorldBossContrib(_r_.getLong(_pn_ + "WorldBossContrib"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "ActiveQuests", Zeze.Serialize.Helper.encodeJson(_ActiveQuests));
        _s_.appendString(_pn_ + "CompletedQuests", Zeze.Serialize.Helper.encodeJson(_CompletedQuests));
        _s_.appendString(_pn_ + "Tracks", Zeze.Serialize.Helper.encodeJson(_Tracks));
        _s_.appendString(_pn_ + "AuditLog", Zeze.Serialize.Helper.encodeJson(_AuditLog));
        _s_.appendInt(_pn_ + "DailyScore", getDailyScore());
        _s_.appendLong(_pn_ + "WorldBossContrib", getWorldBossContrib());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ActiveQuests", "map", "int", "demo.Game.BQuestState"));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "CompletedQuests", "set", "", "int"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Tracks", "list", "", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "AuditLog", "list", "", "demo.Game.BLogEntry"));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "DailyScore", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "WorldBossContrib", "long", "", ""));
        return _v_;
    }
}

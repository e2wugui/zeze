// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BItemExtraEquip extends Zeze.Transaction.Bean implements BItemExtraEquipReadOnly {
    public static final long TYPEID = 8689734535489661637L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BItemExtraEquip.class, TYPEID, BItemExtraEquip::new)
            .field(1, "EnhanceLevel", "int")
            .field(2, "Durability", "int")
            .field(3, "SocketCount", "int")
            .field(4, "BindTag", "string")
            .list(5, "Affixes", BAffix.class)
            .map(6, "Gems", "int", "int")
            .build();

    private int _EnhanceLevel;
    private int _Durability;
    private int _SocketCount;
    private String _BindTag;
    private final Zeze.Transaction.Collections.PList2<demo.Game.BAffix> _Affixes;
    private static final Zeze.Transaction.Collections.List2Meta<demo.Game.BAffix> meta1_Affixes
            = Zeze.Transaction.Collections.List2Meta.get(demo.Game.BAffix.class);

    private final Zeze.Transaction.Collections.PMap1<Integer, Integer> _Gems;
    private static final Zeze.Transaction.Collections.Map1Meta<Integer, Integer> meta2_Gems
            = Zeze.Transaction.Collections.Map1Meta.get(Integer.class, Integer.class);

    private static final java.lang.invoke.VarHandle vh_EnhanceLevel;
    private static final java.lang.invoke.VarHandle vh_Durability;
    private static final java.lang.invoke.VarHandle vh_SocketCount;
    private static final java.lang.invoke.VarHandle vh_BindTag;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_EnhanceLevel = _l_.findVarHandle(BItemExtraEquip.class, "_EnhanceLevel", int.class);
            vh_Durability = _l_.findVarHandle(BItemExtraEquip.class, "_Durability", int.class);
            vh_SocketCount = _l_.findVarHandle(BItemExtraEquip.class, "_SocketCount", int.class);
            vh_BindTag = _l_.findVarHandle(BItemExtraEquip.class, "_BindTag", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getEnhanceLevel() {
        if (!isManaged())
            return _EnhanceLevel;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _EnhanceLevel;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _EnhanceLevel;
    }

    public void setEnhanceLevel(int _v_) {
        if (!isManaged()) {
            _EnhanceLevel = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_EnhanceLevel, _v_));
    }

    @Override
    public int getDurability() {
        if (!isManaged())
            return _Durability;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Durability;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Durability;
    }

    public void setDurability(int _v_) {
        if (!isManaged()) {
            _Durability = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Durability, _v_));
    }

    @Override
    public int getSocketCount() {
        if (!isManaged())
            return _SocketCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SocketCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _SocketCount;
    }

    public void setSocketCount(int _v_) {
        if (!isManaged()) {
            _SocketCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_SocketCount, _v_));
    }

    @Override
    public String getBindTag() {
        if (!isManaged())
            return _BindTag;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _BindTag;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 4);
        return log != null ? log.stringValue() : _BindTag;
    }

    public void setBindTag(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _BindTag = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 4, vh_BindTag, _v_));
    }

    public Zeze.Transaction.Collections.PList2<demo.Game.BAffix> getAffixes() {
        return _Affixes;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BAffix, demo.Game.BAffixReadOnly> getAffixesReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_Affixes);
    }

    public Zeze.Transaction.Collections.PMap1<Integer, Integer> getGems() {
        return _Gems;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Integer> getGemsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_Gems);
    }

    public BItemExtraEquip() {
        _BindTag = "";
        _Affixes = new Zeze.Transaction.Collections.PList2<>(5, meta1_Affixes);
        _Gems = new Zeze.Transaction.Collections.PMap1<>(6, meta2_Gems);
    }

    public BItemExtraEquip(int _EnhanceLevel_, int _Durability_, int _SocketCount_, @Nullable String _BindTag_) {
        _EnhanceLevel = _EnhanceLevel_;
        _Durability = _Durability_;
        _SocketCount = _SocketCount_;
        if (_BindTag_ == null)
            _BindTag_ = "";
        _BindTag = _BindTag_;
        _Affixes = new Zeze.Transaction.Collections.PList2<>(5, meta1_Affixes);
        _Gems = new Zeze.Transaction.Collections.PMap1<>(6, meta2_Gems);
    }

    @Override
    public void reset() {
        setEnhanceLevel(0);
        setDurability(0);
        setSocketCount(0);
        setBindTag("");
        _Affixes.clear();
        _Gems.clear();
        _unknown_ = null;
    }

    public void assign(BItemExtraEquip _o_) {
        if (_o_ == this)
            return;
        setEnhanceLevel(_o_.getEnhanceLevel());
        setDurability(_o_.getDurability());
        setSocketCount(_o_.getSocketCount());
        setBindTag(_o_.getBindTag());
        _Affixes.assign(_o_._Affixes);
        _Gems.assign(_o_._Gems);
        _unknown_ = _o_._unknown_;
    }

    public BItemExtraEquip copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BItemExtraEquip copy() {
        var _c_ = new BItemExtraEquip();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BItemExtraEquip _a_, BItemExtraEquip _b_) {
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
        _s_.append("demo.Game.BItemExtraEquip: {\n");
        _s_.append(_i1_).append("EnhanceLevel=").append(getEnhanceLevel()).append(",\n");
        _s_.append(_i1_).append("Durability=").append(getDurability()).append(",\n");
        _s_.append(_i1_).append("SocketCount=").append(getSocketCount()).append(",\n");
        _s_.append(_i1_).append("BindTag=").append(getBindTag()).append(",\n");
        _s_.append(_i1_).append("Affixes=[");
        if (!_Affixes.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Affixes) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Affixes.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("Gems={");
        if (!_Gems.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Gems.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Gems.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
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
            int _x_ = getEnhanceLevel();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getDurability();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getSocketCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getBindTag();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _Affixes.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
            }
        }
        {
            var _x_ = _Gems.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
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
            setEnhanceLevel(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setEnhanceLevel(0);
        if (_i_ == 2) {
            setDurability(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDurability(0);
        if (_i_ == 3) {
            setSocketCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSocketCount(0);
        if (_i_ == 4) {
            setBindTag(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setBindTag("");
        if (_i_ == 5) {
            var _x_ = _Affixes;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new demo.Game.BAffix(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Affixes.clear();
        if (_i_ == 6) {
            var _x_ = _Gems;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadInt(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Gems.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItemExtraEquip))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItemExtraEquip)_o_;
        if (getEnhanceLevel() != _b_.getEnhanceLevel())
            return false;
        if (getDurability() != _b_.getDurability())
            return false;
        if (getSocketCount() != _b_.getSocketCount())
            return false;
        if (!getBindTag().equals(_b_.getBindTag()))
            return false;
        if (!_Affixes.equals(_b_._Affixes))
            return false;
        if (!_Gems.equals(_b_._Gems))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Affixes.initRootInfo(_r_, this);
        _Gems.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Affixes.initRootInfoWithRedo(_r_, this);
        _Gems.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getEnhanceLevel() < 0)
            return true;
        if (getDurability() < 0)
            return true;
        if (getSocketCount() < 0)
            return true;
        for (var _v_ : _Affixes) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Gems.values()) {
            if (_v_ < 0)
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _EnhanceLevel = _o_.ReadInt(_t_); return true;
        case 2: _Durability = _o_.ReadInt(_t_); return true;
        case 3: _SocketCount = _o_.ReadInt(_t_); return true;
        case 4: _BindTag = _o_.ReadString(_t_); return true;
        case 5: _Affixes.applyDelta(_t_, _o_); return true;
        case 6: _Gems.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setEnhanceLevel(_r_.getInt(_pn_ + "EnhanceLevel"));
        setDurability(_r_.getInt(_pn_ + "Durability"));
        setSocketCount(_r_.getInt(_pn_ + "SocketCount"));
        setBindTag(_r_.getString(_pn_ + "BindTag"));
        if (getBindTag() == null)
            setBindTag("");
        Zeze.Serialize.Helper.decodeJsonList(_Affixes, demo.Game.BAffix.class, _r_.getString(_pn_ + "Affixes"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Gems", _Gems, _r_.getString(_pn_ + "Gems"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "EnhanceLevel", getEnhanceLevel());
        _s_.appendInt(_pn_ + "Durability", getDurability());
        _s_.appendInt(_pn_ + "SocketCount", getSocketCount());
        _s_.appendString(_pn_ + "BindTag", getBindTag());
        _s_.appendString(_pn_ + "Affixes", Zeze.Serialize.Helper.encodeJson(_Affixes));
        _s_.appendString(_pn_ + "Gems", Zeze.Serialize.Helper.encodeJson(_Gems));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "EnhanceLevel", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Durability", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SocketCount", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "BindTag", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "Affixes", "list", "", "demo.Game.BAffix"));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Gems", "map", "int", "int"));
        return _v_;
    }
}

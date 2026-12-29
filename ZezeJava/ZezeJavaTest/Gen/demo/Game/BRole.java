// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BRole extends Zeze.Transaction.Bean implements BRoleReadOnly {
    public static final long TYPEID = 6807186162468233202L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BRole.class, TYPEID, BRole::new)
            .field(1, "Level", "int")
            .field(2, "Exp", "long")
            .field(3, "Money", "long")
            .field(4, "Hp", "int")
            .field(5, "DamageTotal", "long")
            .field(6, "Name", "string")
            .field(7, "Title", "string")
            .field(8, "Appearance", "string")
            .field(9, "GuildId", "long")
            .field(10, "CombatPower", "long")
            .field(11, "MapId", "int")
            .field(12, "PosX", "int")
            .field(13, "PosY", "int")
            .map(14, "Buffs", "int", "long")
            .set(15, "Tags", "string")
            .map(16, "Stats", "int", "int")
            .field(17, "LastLoginMs", "long")
            .field(18, "OnlineSeconds", "long")
            .build();

    private int _Level;
    private long _Exp;
    private long _Money;
    private int _Hp;
    private long _DamageTotal;
    private String _Name;
    private String _Title;
    private String _Appearance;
    private long _GuildId;
    private long _CombatPower;
    private int _MapId;
    private int _PosX;
    private int _PosY;
    private final Zeze.Transaction.Collections.PMap1<Integer, Long> _Buffs;
    private static final Zeze.Transaction.Collections.Map1Meta<Integer, Long> meta2_Buffs
            = Zeze.Transaction.Collections.Map1Meta.get(Integer.class, Long.class);

    private final Zeze.Transaction.Collections.PSet1<String> _Tags;
    private static final Zeze.Transaction.Collections.Set1Meta<String> meta1_Tags
            = Zeze.Transaction.Collections.Set1Meta.get(String.class);

    private final Zeze.Transaction.Collections.PMap1<Integer, Integer> _Stats;
    private static final Zeze.Transaction.Collections.Map1Meta<Integer, Integer> meta2_Stats
            = Zeze.Transaction.Collections.Map1Meta.get(Integer.class, Integer.class);

    private long _LastLoginMs;
    private long _OnlineSeconds;

    private static final java.lang.invoke.VarHandle vh_Level;
    private static final java.lang.invoke.VarHandle vh_Exp;
    private static final java.lang.invoke.VarHandle vh_Money;
    private static final java.lang.invoke.VarHandle vh_Hp;
    private static final java.lang.invoke.VarHandle vh_DamageTotal;
    private static final java.lang.invoke.VarHandle vh_Name;
    private static final java.lang.invoke.VarHandle vh_Title;
    private static final java.lang.invoke.VarHandle vh_Appearance;
    private static final java.lang.invoke.VarHandle vh_GuildId;
    private static final java.lang.invoke.VarHandle vh_CombatPower;
    private static final java.lang.invoke.VarHandle vh_MapId;
    private static final java.lang.invoke.VarHandle vh_PosX;
    private static final java.lang.invoke.VarHandle vh_PosY;
    private static final java.lang.invoke.VarHandle vh_LastLoginMs;
    private static final java.lang.invoke.VarHandle vh_OnlineSeconds;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Level = _l_.findVarHandle(BRole.class, "_Level", int.class);
            vh_Exp = _l_.findVarHandle(BRole.class, "_Exp", long.class);
            vh_Money = _l_.findVarHandle(BRole.class, "_Money", long.class);
            vh_Hp = _l_.findVarHandle(BRole.class, "_Hp", int.class);
            vh_DamageTotal = _l_.findVarHandle(BRole.class, "_DamageTotal", long.class);
            vh_Name = _l_.findVarHandle(BRole.class, "_Name", String.class);
            vh_Title = _l_.findVarHandle(BRole.class, "_Title", String.class);
            vh_Appearance = _l_.findVarHandle(BRole.class, "_Appearance", String.class);
            vh_GuildId = _l_.findVarHandle(BRole.class, "_GuildId", long.class);
            vh_CombatPower = _l_.findVarHandle(BRole.class, "_CombatPower", long.class);
            vh_MapId = _l_.findVarHandle(BRole.class, "_MapId", int.class);
            vh_PosX = _l_.findVarHandle(BRole.class, "_PosX", int.class);
            vh_PosY = _l_.findVarHandle(BRole.class, "_PosY", int.class);
            vh_LastLoginMs = _l_.findVarHandle(BRole.class, "_LastLoginMs", long.class);
            vh_OnlineSeconds = _l_.findVarHandle(BRole.class, "_OnlineSeconds", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getLevel() {
        if (!isManaged())
            return _Level;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Level;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Level;
    }

    public void setLevel(int _v_) {
        if (!isManaged()) {
            _Level = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Level, _v_));
    }

    @Override
    public long getExp() {
        if (!isManaged())
            return _Exp;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Exp;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Exp;
    }

    public void setExp(long _v_) {
        if (!isManaged()) {
            _Exp = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_Exp, _v_));
    }

    @Override
    public long getMoney() {
        if (!isManaged())
            return _Money;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Money;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Money;
    }

    public void setMoney(long _v_) {
        if (!isManaged()) {
            _Money = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_Money, _v_));
    }

    @Override
    public int getHp() {
        if (!isManaged())
            return _Hp;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Hp;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Hp;
    }

    public void setHp(int _v_) {
        if (!isManaged()) {
            _Hp = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_Hp, _v_));
    }

    @Override
    public long getDamageTotal() {
        if (!isManaged())
            return _DamageTotal;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DamageTotal;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _DamageTotal;
    }

    public void setDamageTotal(long _v_) {
        if (!isManaged()) {
            _DamageTotal = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_DamageTotal, _v_));
    }

    @Override
    public String getName() {
        if (!isManaged())
            return _Name;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Name;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 6);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 6, vh_Name, _v_));
    }

    @Override
    public String getTitle() {
        if (!isManaged())
            return _Title;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Title;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 7);
        return log != null ? log.stringValue() : _Title;
    }

    public void setTitle(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Title = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 7, vh_Title, _v_));
    }

    @Override
    public String getAppearance() {
        if (!isManaged())
            return _Appearance;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Appearance;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 8);
        return log != null ? log.stringValue() : _Appearance;
    }

    public void setAppearance(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Appearance = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 8, vh_Appearance, _v_));
    }

    @Override
    public long getGuildId() {
        if (!isManaged())
            return _GuildId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _GuildId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 9);
        return log != null ? log.value : _GuildId;
    }

    public void setGuildId(long _v_) {
        if (!isManaged()) {
            _GuildId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 9, vh_GuildId, _v_));
    }

    @Override
    public long getCombatPower() {
        if (!isManaged())
            return _CombatPower;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _CombatPower;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 10);
        return log != null ? log.value : _CombatPower;
    }

    public void setCombatPower(long _v_) {
        if (!isManaged()) {
            _CombatPower = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 10, vh_CombatPower, _v_));
    }

    @Override
    public int getMapId() {
        if (!isManaged())
            return _MapId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _MapId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 11);
        return log != null ? log.value : _MapId;
    }

    public void setMapId(int _v_) {
        if (!isManaged()) {
            _MapId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 11, vh_MapId, _v_));
    }

    @Override
    public int getPosX() {
        if (!isManaged())
            return _PosX;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _PosX;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 12);
        return log != null ? log.value : _PosX;
    }

    public void setPosX(int _v_) {
        if (!isManaged()) {
            _PosX = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 12, vh_PosX, _v_));
    }

    @Override
    public int getPosY() {
        if (!isManaged())
            return _PosY;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _PosY;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 13);
        return log != null ? log.value : _PosY;
    }

    public void setPosY(int _v_) {
        if (!isManaged()) {
            _PosY = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 13, vh_PosY, _v_));
    }

    public Zeze.Transaction.Collections.PMap1<Integer, Long> getBuffs() {
        return _Buffs;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Long> getBuffsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_Buffs);
    }

    public Zeze.Transaction.Collections.PSet1<String> getTags() {
        return _Tags;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<String> getTagsReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_Tags);
    }

    public Zeze.Transaction.Collections.PMap1<Integer, Integer> getStats() {
        return _Stats;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Integer> getStatsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_Stats);
    }

    @Override
    public long getLastLoginMs() {
        if (!isManaged())
            return _LastLoginMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LastLoginMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 17);
        return log != null ? log.value : _LastLoginMs;
    }

    public void setLastLoginMs(long _v_) {
        if (!isManaged()) {
            _LastLoginMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 17, vh_LastLoginMs, _v_));
    }

    @Override
    public long getOnlineSeconds() {
        if (!isManaged())
            return _OnlineSeconds;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _OnlineSeconds;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 18);
        return log != null ? log.value : _OnlineSeconds;
    }

    public void setOnlineSeconds(long _v_) {
        if (!isManaged()) {
            _OnlineSeconds = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 18, vh_OnlineSeconds, _v_));
    }

    public BRole() {
        _Name = "";
        _Title = "";
        _Appearance = "";
        _Buffs = new Zeze.Transaction.Collections.PMap1<>(14, meta2_Buffs);
        _Tags = new Zeze.Transaction.Collections.PSet1<>(15, meta1_Tags);
        _Stats = new Zeze.Transaction.Collections.PMap1<>(16, meta2_Stats);
    }

    public BRole(int _Level_, long _Exp_, long _Money_, int _Hp_, long _DamageTotal_, @Nullable String _Name_, @Nullable String _Title_, @Nullable String _Appearance_, long _GuildId_, long _CombatPower_, int _MapId_, int _PosX_, int _PosY_, long _LastLoginMs_, long _OnlineSeconds_) {
        _Level = _Level_;
        _Exp = _Exp_;
        _Money = _Money_;
        _Hp = _Hp_;
        _DamageTotal = _DamageTotal_;
        if (_Name_ == null)
            _Name_ = "";
        _Name = _Name_;
        if (_Title_ == null)
            _Title_ = "";
        _Title = _Title_;
        if (_Appearance_ == null)
            _Appearance_ = "";
        _Appearance = _Appearance_;
        _GuildId = _GuildId_;
        _CombatPower = _CombatPower_;
        _MapId = _MapId_;
        _PosX = _PosX_;
        _PosY = _PosY_;
        _Buffs = new Zeze.Transaction.Collections.PMap1<>(14, meta2_Buffs);
        _Tags = new Zeze.Transaction.Collections.PSet1<>(15, meta1_Tags);
        _Stats = new Zeze.Transaction.Collections.PMap1<>(16, meta2_Stats);
        _LastLoginMs = _LastLoginMs_;
        _OnlineSeconds = _OnlineSeconds_;
    }

    @Override
    public void reset() {
        setLevel(0);
        setExp(0);
        setMoney(0);
        setHp(0);
        setDamageTotal(0);
        setName("");
        setTitle("");
        setAppearance("");
        setGuildId(0);
        setCombatPower(0);
        setMapId(0);
        setPosX(0);
        setPosY(0);
        _Buffs.clear();
        _Tags.clear();
        _Stats.clear();
        setLastLoginMs(0);
        setOnlineSeconds(0);
        _unknown_ = null;
    }

    public void assign(BRole _o_) {
        if (_o_ == this)
            return;
        setLevel(_o_.getLevel());
        setExp(_o_.getExp());
        setMoney(_o_.getMoney());
        setHp(_o_.getHp());
        setDamageTotal(_o_.getDamageTotal());
        setName(_o_.getName());
        setTitle(_o_.getTitle());
        setAppearance(_o_.getAppearance());
        setGuildId(_o_.getGuildId());
        setCombatPower(_o_.getCombatPower());
        setMapId(_o_.getMapId());
        setPosX(_o_.getPosX());
        setPosY(_o_.getPosY());
        _Buffs.assign(_o_._Buffs);
        _Tags.assign(_o_._Tags);
        _Stats.assign(_o_._Stats);
        setLastLoginMs(_o_.getLastLoginMs());
        setOnlineSeconds(_o_.getOnlineSeconds());
        _unknown_ = _o_._unknown_;
    }

    public BRole copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BRole copy() {
        var _c_ = new BRole();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BRole _a_, BRole _b_) {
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
        _s_.append("demo.Game.BRole: {\n");
        _s_.append(_i1_).append("Level=").append(getLevel()).append(",\n");
        _s_.append(_i1_).append("Exp=").append(getExp()).append(",\n");
        _s_.append(_i1_).append("Money=").append(getMoney()).append(",\n");
        _s_.append(_i1_).append("Hp=").append(getHp()).append(",\n");
        _s_.append(_i1_).append("DamageTotal=").append(getDamageTotal()).append(",\n");
        _s_.append(_i1_).append("Name=").append(getName()).append(",\n");
        _s_.append(_i1_).append("Title=").append(getTitle()).append(",\n");
        _s_.append(_i1_).append("Appearance=").append(getAppearance()).append(",\n");
        _s_.append(_i1_).append("GuildId=").append(getGuildId()).append(",\n");
        _s_.append(_i1_).append("CombatPower=").append(getCombatPower()).append(",\n");
        _s_.append(_i1_).append("MapId=").append(getMapId()).append(",\n");
        _s_.append(_i1_).append("PosX=").append(getPosX()).append(",\n");
        _s_.append(_i1_).append("PosY=").append(getPosY()).append(",\n");
        _s_.append(_i1_).append("Buffs={");
        if (!_Buffs.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Buffs.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Buffs.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Tags={");
        if (!_Tags.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Tags) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Tags.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Stats={");
        if (!_Stats.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Stats.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Stats.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("LastLoginMs=").append(getLastLoginMs()).append(",\n");
        _s_.append(_i1_).append("OnlineSeconds=").append(getOnlineSeconds()).append('\n');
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
            int _x_ = getLevel();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getExp();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getMoney();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getHp();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getDamageTotal();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getTitle();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getAppearance();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            long _x_ = getGuildId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getCombatPower();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 10, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getMapId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 11, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getPosX();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 12, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getPosY();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 13, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _Buffs.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 14, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            var _x_ = _Tags.getSet();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 15, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                _x_.forEach(_v_ -> {
                    _o_.WriteString(_v_);
                });
            }
        }
        {
            var _x_ = _Stats.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 16, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            long _x_ = getLastLoginMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 17, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getOnlineSeconds();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 18, ByteBuffer.INTEGER);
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
            setLevel(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLevel(0);
        if (_i_ == 2) {
            setExp(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExp(0);
        if (_i_ == 3) {
            setMoney(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMoney(0);
        if (_i_ == 4) {
            setHp(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHp(0);
        if (_i_ == 5) {
            setDamageTotal(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDamageTotal(0);
        if (_i_ == 6) {
            setName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setName("");
        if (_i_ == 7) {
            setTitle(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTitle("");
        if (_i_ == 8) {
            setAppearance(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAppearance("");
        if (_i_ == 9) {
            setGuildId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setGuildId(0);
        if (_i_ == 10) {
            setCombatPower(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCombatPower(0);
        if (_i_ == 11) {
            setMapId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMapId(0);
        if (_i_ == 12) {
            setPosX(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPosX(0);
        if (_i_ == 13) {
            setPosY(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPosY(0);
        if (_i_ == 14) {
            var _x_ = _Buffs;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadLong(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Buffs.clear();
        if (_i_ == 15) {
            var _x_ = _Tags;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Tags.clear();
        if (_i_ == 16) {
            var _x_ = _Stats;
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
            _Stats.clear();
        if (_i_ == 17) {
            setLastLoginMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLastLoginMs(0);
        if (_i_ == 18) {
            setOnlineSeconds(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setOnlineSeconds(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BRole))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BRole)_o_;
        if (getLevel() != _b_.getLevel())
            return false;
        if (getExp() != _b_.getExp())
            return false;
        if (getMoney() != _b_.getMoney())
            return false;
        if (getHp() != _b_.getHp())
            return false;
        if (getDamageTotal() != _b_.getDamageTotal())
            return false;
        if (!getName().equals(_b_.getName()))
            return false;
        if (!getTitle().equals(_b_.getTitle()))
            return false;
        if (!getAppearance().equals(_b_.getAppearance()))
            return false;
        if (getGuildId() != _b_.getGuildId())
            return false;
        if (getCombatPower() != _b_.getCombatPower())
            return false;
        if (getMapId() != _b_.getMapId())
            return false;
        if (getPosX() != _b_.getPosX())
            return false;
        if (getPosY() != _b_.getPosY())
            return false;
        if (!_Buffs.equals(_b_._Buffs))
            return false;
        if (!_Tags.equals(_b_._Tags))
            return false;
        if (!_Stats.equals(_b_._Stats))
            return false;
        if (getLastLoginMs() != _b_.getLastLoginMs())
            return false;
        if (getOnlineSeconds() != _b_.getOnlineSeconds())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Buffs.initRootInfo(_r_, this);
        _Tags.initRootInfo(_r_, this);
        _Stats.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Buffs.initRootInfoWithRedo(_r_, this);
        _Tags.initRootInfoWithRedo(_r_, this);
        _Stats.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getLevel() < 0)
            return true;
        if (getExp() < 0)
            return true;
        if (getMoney() < 0)
            return true;
        if (getHp() < 0)
            return true;
        if (getDamageTotal() < 0)
            return true;
        if (getGuildId() < 0)
            return true;
        if (getCombatPower() < 0)
            return true;
        if (getMapId() < 0)
            return true;
        if (getPosX() < 0)
            return true;
        if (getPosY() < 0)
            return true;
        for (var _v_ : _Buffs.values()) {
            if (_v_ < 0)
                return true;
        }
        for (var _v_ : _Stats.values()) {
            if (_v_ < 0)
                return true;
        }
        if (getLastLoginMs() < 0)
            return true;
        if (getOnlineSeconds() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Level = _o_.ReadInt(_t_); return true;
        case 2: _Exp = _o_.ReadLong(_t_); return true;
        case 3: _Money = _o_.ReadLong(_t_); return true;
        case 4: _Hp = _o_.ReadInt(_t_); return true;
        case 5: _DamageTotal = _o_.ReadLong(_t_); return true;
        case 6: _Name = _o_.ReadString(_t_); return true;
        case 7: _Title = _o_.ReadString(_t_); return true;
        case 8: _Appearance = _o_.ReadString(_t_); return true;
        case 9: _GuildId = _o_.ReadLong(_t_); return true;
        case 10: _CombatPower = _o_.ReadLong(_t_); return true;
        case 11: _MapId = _o_.ReadInt(_t_); return true;
        case 12: _PosX = _o_.ReadInt(_t_); return true;
        case 13: _PosY = _o_.ReadInt(_t_); return true;
        case 14: _Buffs.applyDelta(_t_, _o_); return true;
        case 15: _Tags.applyDelta(_t_, _o_); return true;
        case 16: _Stats.applyDelta(_t_, _o_); return true;
        case 17: _LastLoginMs = _o_.ReadLong(_t_); return true;
        case 18: _OnlineSeconds = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setLevel(_r_.getInt(_pn_ + "Level"));
        setExp(_r_.getLong(_pn_ + "Exp"));
        setMoney(_r_.getLong(_pn_ + "Money"));
        setHp(_r_.getInt(_pn_ + "Hp"));
        setDamageTotal(_r_.getLong(_pn_ + "DamageTotal"));
        setName(_r_.getString(_pn_ + "Name"));
        if (getName() == null)
            setName("");
        setTitle(_r_.getString(_pn_ + "Title"));
        if (getTitle() == null)
            setTitle("");
        setAppearance(_r_.getString(_pn_ + "Appearance"));
        if (getAppearance() == null)
            setAppearance("");
        setGuildId(_r_.getLong(_pn_ + "GuildId"));
        setCombatPower(_r_.getLong(_pn_ + "CombatPower"));
        setMapId(_r_.getInt(_pn_ + "MapId"));
        setPosX(_r_.getInt(_pn_ + "PosX"));
        setPosY(_r_.getInt(_pn_ + "PosY"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Buffs", _Buffs, _r_.getString(_pn_ + "Buffs"));
        Zeze.Serialize.Helper.decodeJsonSet(_Tags, String.class, _r_.getString(_pn_ + "Tags"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Stats", _Stats, _r_.getString(_pn_ + "Stats"));
        setLastLoginMs(_r_.getLong(_pn_ + "LastLoginMs"));
        setOnlineSeconds(_r_.getLong(_pn_ + "OnlineSeconds"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Level", getLevel());
        _s_.appendLong(_pn_ + "Exp", getExp());
        _s_.appendLong(_pn_ + "Money", getMoney());
        _s_.appendInt(_pn_ + "Hp", getHp());
        _s_.appendLong(_pn_ + "DamageTotal", getDamageTotal());
        _s_.appendString(_pn_ + "Name", getName());
        _s_.appendString(_pn_ + "Title", getTitle());
        _s_.appendString(_pn_ + "Appearance", getAppearance());
        _s_.appendLong(_pn_ + "GuildId", getGuildId());
        _s_.appendLong(_pn_ + "CombatPower", getCombatPower());
        _s_.appendInt(_pn_ + "MapId", getMapId());
        _s_.appendInt(_pn_ + "PosX", getPosX());
        _s_.appendInt(_pn_ + "PosY", getPosY());
        _s_.appendString(_pn_ + "Buffs", Zeze.Serialize.Helper.encodeJson(_Buffs));
        _s_.appendString(_pn_ + "Tags", Zeze.Serialize.Helper.encodeJson(_Tags));
        _s_.appendString(_pn_ + "Stats", Zeze.Serialize.Helper.encodeJson(_Stats));
        _s_.appendLong(_pn_ + "LastLoginMs", getLastLoginMs());
        _s_.appendLong(_pn_ + "OnlineSeconds", getOnlineSeconds());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Level", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Exp", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Money", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Hp", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "DamageTotal", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Name", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "Title", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "Appearance", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "GuildId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(10, "CombatPower", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(11, "MapId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(12, "PosX", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(13, "PosY", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(14, "Buffs", "map", "int", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(15, "Tags", "set", "", "string"));
        _v_.add(new Zeze.Transaction.VariableMeta(16, "Stats", "map", "int", "int"));
        _v_.add(new Zeze.Transaction.VariableMeta(17, "LastLoginMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(18, "OnlineSeconds", "long", "", ""));
        return _v_;
    }
}

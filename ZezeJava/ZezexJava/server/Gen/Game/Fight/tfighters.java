// auto-generated @formatter:off
package Game.Fight;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

// key is fighter id. 战斗属性是计算值，每次登录或改变时重新计算。
@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tfighters extends TableX<Game.Fight.BFighterId, Game.Fight.BFighter>
        implements TableReadOnly<Game.Fight.BFighterId, Game.Fight.BFighter, Game.Fight.BFighterReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BFighterId.class, BFighter.class);

    public tfighters() {
        super(-2068280414, "Game_Fight_tfighters", null, fixedKeyCheckMode(17));
    }

    public tfighters(String _s_) {
        super(-2068280414, "Game_Fight_tfighters", _s_, fixedKeyCheckMode(17));
    }

    @Override
    public Class<Game.Fight.BFighterId> getKeyClass() {
        return Game.Fight.BFighterId.class;
    }

    @Override
    public Class<Game.Fight.BFighter> getValueClass() {
        return Game.Fight.BFighter.class;
    }

    public static final int VAR_Attack = 1;
    public static final int VAR_Defence = 2;

    @Override
    public Game.Fight.BFighterId decodeKey(ByteBuffer _os_) {
        return Game.Fight.BFighterId.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Game.Fight.BFighterId _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    public Game.Fight.BFighterId decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Game.Fight.BFighterId _v_;
        _p_.add("__key");
        try {
            _v_ = Game.Fight.BFighterId.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Game.Fight.BFighterId _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Game.Fight.BFighter newValue() {
        return new Game.Fight.BFighter();
    }

    @Override
    public @Nullable BFighterReadOnly getReadOnly(Game.Fight.BFighterId _k_) {
        return get(_k_);
    }
}

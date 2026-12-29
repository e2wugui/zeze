// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tAuctionShard extends TableX<Integer, demo.Game.BAuctionShard>
        implements TableReadOnly<Integer, demo.Game.BAuctionShard, demo.Game.BAuctionShardReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("int", BAuctionShard.class);

    public tAuctionShard() {
        super(627134287, "demo_Game_tAuctionShard", null, fixedKeyCheckMode(5));
    }

    public tAuctionShard(String _s_) {
        super(627134287, "demo_Game_tAuctionShard", _s_, fixedKeyCheckMode(5));
    }

    @Override
    public Class<Integer> getKeyClass() {
        return Integer.class;
    }

    @Override
    public Class<demo.Game.BAuctionShard> getValueClass() {
        return demo.Game.BAuctionShard.class;
    }

    public static final int VAR_ShardId = 1;
    public static final int VAR_ActiveOrders = 2;
    public static final int VAR_TotalListed = 3;
    public static final int VAR_TotalSold = 4;

    @Override
    public Integer decodeKey(ByteBuffer _os_) {
        int _v_;
        _v_ = _os_.ReadInt();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(Integer _v_) {
        return ByteBuffer.encodeInt(_v_);
    }

    @Override
    public Integer decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        int _v_;
        _v_ = _s_.getInt("__key");
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Integer _v_) {
        _s_.appendInt("__key", _v_);
    }

    @Override
    public demo.Game.BAuctionShard newValue() {
        return new demo.Game.BAuctionShard();
    }

    @Override
    public @Nullable BAuctionShardReadOnly getReadOnly(Integer _k_) {
        return get(_k_);
    }
}

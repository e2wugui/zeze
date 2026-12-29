// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tAuctionOrder extends TableX<Long, demo.Game.BAuctionOrder>
        implements TableReadOnly<Long, demo.Game.BAuctionOrder, demo.Game.BAuctionOrderReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BAuctionOrder.class);

    public tAuctionOrder() {
        super(461824818, "demo_Game_tAuctionOrder", null, fixedKeyCheckMode(9));
    }

    public tAuctionOrder(String _s_) {
        super(461824818, "demo_Game_tAuctionOrder", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BAuctionOrder> getValueClass() {
        return demo.Game.BAuctionOrder.class;
    }

    public static final int VAR_OrderId = 1;
    public static final int VAR_SellerId = 2;
    public static final int VAR_Item = 3;
    public static final int VAR_Price = 4;
    public static final int VAR_ShardId = 5;
    public static final int VAR_CreateTimeMs = 6;
    public static final int VAR_ExpireTimeMs = 7;
    public static final int VAR_Status = 8;
    public static final int VAR_TimerId = 9;

    @Override
    public Long decodeKey(ByteBuffer _os_) {
        long _v_;
        _v_ = _os_.ReadLong();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(Long _v_) {
        return ByteBuffer.encodeLong(_v_);
    }

    @Override
    public Long decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        long _v_;
        _v_ = _s_.getLong("__key");
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Long _v_) {
        _s_.appendLong("__key", _v_);
    }

    @Override
    public demo.Game.BAuctionOrder newValue() {
        return new demo.Game.BAuctionOrder();
    }

    @Override
    public @Nullable BAuctionOrderReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}

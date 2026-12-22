package Zeze.Component;

import static java.util.Objects.requireNonNull;

import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestAutoKey {
	private static long makeId(int serverId, long index) {
		var bb = ByteBuffer.Allocate(8);
		Assertions.assertTrue(serverId >= 0);
		if (serverId > 0)
			bb.WriteUInt(serverId);
		bb.WriteULong(index);
		Assertions.assertTrue(bb.size() <= 8);
		return ByteBuffer.ToLongBE(bb.Bytes, bb.ReadIndex, bb.size());
	}

	@Test
	public void restartResumesAtReservedWatermark() throws Exception {
		var app = App.getInstance();
		app.Stop();
		Config.DatabaseConf database = null;
		long watermark = -1;
		for (int round = 0; round < 3; round++) {
			try {
				var config = Config.load();
				// 重启要重建网络服务，但 RocksDb 必须重新打开首轮分配的目录。
				if (database != null && database.getDatabaseType() == Config.DbType.RocksDb) {
					config.getDatabaseConfMap().put("", database);
					config.setGlobalCacheManagerHostNameOrAddress(null);
				}
				app.Start(config);
				database = config.getDatabaseConfMap().get("");
				var zeze = requireNonNull(app.Zeze);
				var serverId = zeze.getConfig().getServerId();
				var key = zeze.getAutoKey("test1");
				var seed = key.getSeed();
				if (round > 0)
					Assertions.assertEquals(watermark, seed, "restart round=" + round);
				watermark = seed + key.getAllocateCount();
				for (int offset = 1; offset <= 2; offset++) {
					long expected = makeId(serverId, seed + offset);
					var actual = new Zeze.Util.OutLong();
					Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
						actual.value = key.nextId();
						return Procedure.Success;
					}, "AutoKey.nextId").call());
					Assertions.assertEquals(expected, actual.value, "round=" + round + ", offset=" + offset);
				}
				Assertions.assertEquals(watermark, key.getSeed(), "reserved round=" + round);
			} finally {
				app.Stop();
			}
		}
	}

	@Test
	public void zeroIdRejectedAndPositiveServerIdDecoded() {
		var error = Assertions.assertThrows(IllegalArgumentException.class, () -> AutoKey.getServerIdFromId(0L));
		Assertions.assertTrue(error.getMessage().contains("id must not be 0"), error::getMessage);
		Assertions.assertEquals(7, AutoKey.getServerIdFromId(makeId(7, 1)));
	}
}

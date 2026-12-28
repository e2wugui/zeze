import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import ConfCsDynamicLogs.Demo.Amount;
import ConfCsDynamicLogs.Demo.AmountValue;
import ConfCsDynamicLogs.Demo.Detail;
import ConfCsDynamicLogs.Demo.Order;
import ConfCsDynamicLogs.Demo.Quantity;
import ConfCsDynamicLogs.Demo.QuantityValue;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableDynamic;

public final class WriteChanges {

    public static void main(String[] args) throws Exception {
        var config = new Config();
        config.setServiceManager("disable");
        config.setTakeoverMode("off");
        config.setCheckpointMode(CheckpointMode.Immediately);
        config.setDefaultTableConf(new Config.TableConf());
        var database = new Config.DatabaseConf();
        database.setDatabaseUrl("confcs_dynamic_logs");
        config.getDatabaseConfMap().put("", database);
        var app = new Application("ConfCsDynamicLogs", config);
        try {
            app.start();
            var table = new TableDynamic<Long, Order>(app, "confcs_dynamic_orders",
                    key -> {
                        var bb = ByteBuffer.Allocate();
                        bb.WriteLong(key);
                        return bb;
                    },
                    ByteBuffer::ReadLong, Order::new, false, null, Long.class, Order.class);
            var changes = new ArrayList<byte[]>();
            var snapshots = new ArrayList<byte[]>();
            table.getChangeListenerMap().addListener((key, record) -> {
                var snapshot = ByteBuffer.Allocate();
                if (record.getState() != Zeze.Transaction.Changes.Record.Remove)
                    record.getValue().encode(snapshot);
                snapshots.add(snapshot.Copy());
                changes.add(table.encodeChangeListenerWithSpecialName("orders", key, record).Copy());
            });
            run(app, () -> table.put(1L, new Order()));
            run(app, () -> {
                var order = table.get(1L);
                var item = new QuantityValue();
                item.setBean(new Quantity(42));
                order.getQuantities().add(item);
            });
            run(app, () -> table.get(1L).setDirectQuantity(new Quantity(84)));
            run(app, () -> {
                var order = table.get(1L);
                var item = new QuantityValue();
                item.setBean(new Quantity(21));
                order.getQuantityMap().put(3, item);
                var amount = new AmountValue();
                amount.setBean(new Amount(63));
                order.getAmountSorted().put(5, amount);
            });
            run(app, () -> ((Quantity)table.get(1L).getQuantities().get(0).getBean()).setValue(43));
            run(app, () -> table.get(1L).getDirectQuantity().reset());
            run(app, () -> {
                var detail = table.get(1L).getDetail();
                detail.setPayload(new Quantity(64));
                detail.setRevision(1);
            });
            run(app, () -> ((Quantity)table.get(1L).getDetail().getPayload().getBean()).setValue(65));
            run(app, () -> {
                var detail = new Detail();
                detail.setPayload(new Quantity(90));
                detail.setRevision(2);
                table.get(1L).setDetail(detail);
            });
            run(app, () -> {
                var o = table.get(1L);
                o.getNumbers().addAll(List.of(1, 2, 3, 4));
                o.getLabels().addAll(List.of(1, 2));
                o.getPrices().put(1, 40L);
                o.getSorted().put(3, 50);
                o.getLines().addAll(List.of(new Quantity(1), new Quantity(2)));
                o.getItems().put(1, new Quantity(3));
                o.getOrdered().put(2, new Quantity(4));
                o.setTotal(new java.math.BigDecimal("1.23E+7"));
                o.setNote("订单");
                o.getCodes().addAll(List.of((byte)-1, (byte)1));
                o.getWeights().add(3.5f);
                o.setEnabled(true);
                o.setByteValue((byte)-1);
                o.setShortValue((short)-300);
                o.setUnits(123456);
                o.setSerial(Long.MIN_VALUE);
                o.setRatio(0.25f);
                o.setWeight(-0.125);
                o.setDataBytes(new Zeze.Net.Binary(new byte[]{1, 2, 3}));
                o.setProductKey(new ConfCsDynamicLogs.Demo.ItemKey(91));
                o.setPoint(new Zeze.Serialize.Vector2(1, 2));
                o.setPosition(new Zeze.Serialize.Vector3(1, 2, 3));
                o.setColor(new Zeze.Serialize.Vector4(1, 2, 3, 4));
                o.setRotation(new Zeze.Serialize.Quaternion(1, 2, 3, 4));
                o.setCell(new Zeze.Serialize.Vector2Int(-1, 2));
                o.setGridPoint(new Zeze.Serialize.Vector3Int(1, -2, 3));
            });
            run(app, () -> {
                var o = table.get(1L);
                o.getNumbers().set(1, 9);
                o.getNumbers().set(2, 8);
                o.getNumbers().remove(0);
                o.getNumbers().remove(0);
                o.getLabels().remove(1);
                o.getLabels().add(3);
                o.getPrices().remove(1);
                o.getPrices().put(2, 77L);
                o.getSorted().remove(3);
                o.getLines().get(1).setValue(23);
                o.getLines().remove(0);
                o.getItems().get(1).setValue(33);
                o.getOrdered().get(2).setValue(44);
                o.getQuantities().get(0).setBean(new Quantity(99));
                o.getQuantityMap().get(3).reset();
                o.getAmountSorted().get(5).setBean(new Amount(88));
                o.getCodes().remove(0);
                o.getWeights().set(0, 2.5f);
                o.setNote("");
            });
            var random = new Random(42);
            for (int i = 0; i < 32; i++) {
                run(app, () -> {
                    var o = table.get(1L);
                    var list = o.getNumbers();
                    if (random.nextBoolean())
                        list.clear();
                    for (int j = 0; j < 8; j++) {
                        int key = random.nextInt(5);
                        list.add(random.nextInt(list.size() + 1), key);
                        if (random.nextBoolean())
                            list.remove(random.nextInt(list.size()));
                        if (random.nextBoolean())
                            o.getPrices().put(key, random.nextLong());
                        else
                            o.getPrices().remove(key);
                    }
                });
            }
            run(app, () -> table.remove(1L));
            if (changes.size() != 44)
                throw new AssertionError("Unexpected changes: " + changes.size());
            for (int i = 0; i < changes.size(); i++) {
                Files.write(Path.of(args[0], i + ".bin"), changes.get(i));
                Files.write(Path.of(args[0], i + ".snapshot"), snapshots.get(i));
            }
        } finally {
            app.stop();
        }
    }

    private static void run(Application app, Runnable change) {
        long result = app.newProcedure(() -> {
            change.run();
            return Procedure.Success;
        }, "WriteChange").call();
        if (result != Procedure.Success)
            throw new AssertionError("transaction failed: " + result);
    }
}

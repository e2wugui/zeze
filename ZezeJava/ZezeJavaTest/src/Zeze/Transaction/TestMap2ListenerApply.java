package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.History.Helper;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import Zeze.Transaction.Collections.LogList2;
import Zeze.Transaction.Collections.LogMap2;
import Zeze.Transaction.Collections.LogSortedMap2;
import demo.Bean1;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import org.junit.jupiter.api.Test;

/** Listener projection and incremental delivery can consume the same nested record changes. */
@Fast
public class TestMap2ListenerApply {
    private static BSimple bean(int value) {
        var result = new BSimple();
        result.setInt_1(value);
        return result;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void listenerEncodesAndAppliesMixedAndNestedChanges() throws Exception {
        var app = Map2TestSupport.newApp("Map2ListenerApply");
        var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
        var follower = new AtomicReference<BValue>();
        var completedListeners = new AtomicInteger();
        try {
            Helper.registerTableLogs(table);
            table.getChangeListenerMap().addListener((key, record) -> {
                assertEquals(1L, key);
                var wire = ByteBuffer.Allocate();
                record.encode(wire);
                byte[] capturedBytes = wire.Copy();
                var decoded = new Changes.Record(table);
                var input = ByteBuffer.Wrap(capturedBytes);
                decoded.decode(input);
                assertTrue(input.isEmpty());
                if (decoded.getState() != Changes.Record.Edit) {
                    assertThrows(IllegalStateException.class, () -> record.apply(follower.get()));
                    follower.set((BValue)decoded.apply(follower.get()));
                    completedListeners.incrementAndGet();
                    return;
                }
                var map = (LogMap2<Long, BSimple>)requireNonNull(record.getVariableLog(tflush.VAR_map41));
                var sorted = (LogSortedMap2<Integer, BSimple>)requireNonNull(record.getVariableLog(tflush.VAR_sortedmap2));
                assertEquals(Set.of(1L), map.getChangedWithKey().keySet());
                assertEquals(Set.of(3L, 2L), map.getModified().keySet());
                assertNull(map.getModified().get(2L), "removed 键以 null tombstone 表示");
                assertEquals(Set.of(1), sorted.getChangedWithKey().keySet());
                assertEquals(Set.of(3, 2), sorted.getModified().keySet());
                assertNull(sorted.getModified().get(2));
                var upserts = new HashMap<Long, Integer>();
                map.forEachUpsert((k, v) -> upserts.put(k, v.getInt_1()));
                assertEquals(Map.of(1L, 7, 3L, 31), upserts);
                var sortedUpserts = new HashMap<Integer, Integer>();
                sorted.forEachUpsert((k, v) -> sortedUpserts.put(k, v.getInt_1()));
                assertEquals(Map.of(1, 7, 3, 31), sortedUpserts);

                // The unconverted List2 family is nested beneath a converted Map2 consumption node.
                var recursive = (LogMap2<Long, BValue>)requireNonNull(record.getVariableLog(tflush.VAR_map42Recursive));
                assertTrue(recursive.getModified().isEmpty());
                LogBean nestedLog = requireNonNull(recursive.getChangedWithKey().get(42L));
                assertTrue(requireNonNull(requireNonNull(nestedLog.getVariables()).get(9)) instanceof LogList2<?>);
                var reencodedRecord = ByteBuffer.Allocate();
                record.encode(reencodedRecord);
                assertArrayEquals(capturedBytes, reencodedRecord.Copy(), "listener views must not change the captured wire tree");
                var target = requireNonNull(follower.get());
                var oldMapItem = requireNonNull(target.getMap41().get(1L));
                var oldSortedItem = requireNonNull(target.getSortedmap2().get(1));
                var oldNested = requireNonNull(target.getMap42Recursive().get(42L));
                var oldListItem = oldNested.getList9().get(0);
                var targetVersion = target.version();
                assertSame(target, decoded.apply(target));
                assertEquals(targetVersion, target.version());
                assertSame(oldMapItem, target.getMap41().get(1L));
                assertSame(oldSortedItem, target.getSortedmap2().get(1));
                assertEquals(Set.of(1L, 3L), target.getMap41().keySet());
                assertEquals(Set.of(1, 3), target.getSortedmap2().keySet());
                assertEquals(7, oldMapItem.getInt_1());
                assertEquals(7, oldSortedItem.getInt_1());
                assertEquals(31, requireNonNull(target.getMap41().get(3L)).getInt_1());
                assertEquals(31, requireNonNull(target.getSortedmap2().get(3)).getInt_1());
                assertSame(oldNested, target.getMap42Recursive().get(42L));
                assertSame(oldListItem, oldNested.getList9().get(0));
                assertEquals(7, oldListItem.getV1());
                assertEquals(2, oldNested.getList9().size());
                assertEquals(31, oldNested.getList9().get(1).getV1());
                completedListeners.incrementAndGet();
            });
            assertEquals(Procedure.Success, app.newProcedure(() -> {
                var root = table.getOrAdd(1L);
                root.getMap41().put(1L, bean(5));
                root.getMap41().put(2L, bean(20));
                root.getSortedmap2().put(1, bean(5));
                root.getSortedmap2().put(2, bean(20));
                var nested = new BValue();
                nested.getList9().add(new Bean1(5));
                root.getMap42Recursive().put(42L, nested);
                return Procedure.Success;
            }, "seed").call());
            assertEquals(1, completedListeners.get());
            assertEquals(Procedure.Success, app.newProcedure(() -> {
                var root = table.getOrAdd(1L);
                requireNonNull(root.getMap41().get(1L)).setInt_1(7);
                root.getMap41().remove(2L);
                root.getMap41().put(3L, bean(30));
                requireNonNull(root.getMap41().get(3L)).setInt_1(31);
                requireNonNull(root.getSortedmap2().get(1)).setInt_1(7);
                root.getSortedmap2().remove(2);
                root.getSortedmap2().put(3, bean(30));
                requireNonNull(root.getSortedmap2().get(3)).setInt_1(31);
                var list = requireNonNull(root.getMap42Recursive().get(42L)).getList9();
                list.get(0).setV1(7);
                list.add(new Bean1(30));
                list.get(1).setV1(31);
                return Procedure.Success;
            }, "edit").call());
            assertEquals(2, completedListeners.get(), "callback isolation must not hide a failed assertion");

            assertEquals(Procedure.Success, app.newProcedure(() -> {
                table.remove(1L);
                return Procedure.Success;
            }, "remove").call());
            assertEquals(3, completedListeners.get());
            assertNull(follower.get());
        } finally {
            app.stop();
        }
    }
}

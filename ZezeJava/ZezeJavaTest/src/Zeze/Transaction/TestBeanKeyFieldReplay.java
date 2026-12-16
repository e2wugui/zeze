package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.BeanKeyMeta;
import demo.PageChange;
import demo.PageKey;
import demo.PagePosition;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在空注册表上验证缺失工厂和完整回放，避免其他测试先注册同一类型。 */
@Fast
@ForkedJvm
public class TestBeanKeyFieldReplay {
	@Test
	public void onlyDirectKeyFieldNeedsItsOwnLogFactory() throws Exception {
		var app = Map2TestSupport.newApp("BeanKeyFieldReplay");
		try {
			var table = new TableDynamic<PagePosition, PageChange>(app, "page_change_replay",
					ByteBuffer::encode, PagePosition::readFrom, PageChange::new,
					false, null, PagePosition.class, PageChange.class);
			var records = new ArrayList<byte[]>();
			table.getChangeListenerMap().addListener((key, record) -> {
				var bytes = ByteBuffer.Allocate();
				record.encode(bytes);
				records.add(bytes.Copy());
			});
			var key = new PagePosition(2, 1);
			var next = new PagePosition(4, 3);
			var cursor = new PageKey("suffix", next, "tenant");
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.put(key, new PageChange());
				return Procedure.Success;
			}, "InsertPage").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				Objects.requireNonNull(table.get(key)).setCursor(cursor);
				return Procedure.Success;
			}, "ChangeCursor").call());
			var expected = ByteBuffer.Allocate();
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var row = Objects.requireNonNull(table.get(key));
				row.getHistory().add(key);
				row.getPositions().put(key, next);
				row.getCells().put(key, next, key);
				expected.Reset();
				row.encode(expected);
				return Procedure.Success;
			}, "ChangeCollections").call());
			assertEquals(3, records.size());
			var missing = assertThrows(UnsupportedOperationException.class,
					() -> new Changes.Record(table).decode(ByteBuffer.Wrap(records.get(1))));
			assertEquals("unknown log typeId=" + BeanKeyMeta.get(PageKey.class).logTypeId, missing.getMessage());

			LogRegistry.registerTable(table);
			var nested = BeanKeyMeta.get(PagePosition.class);
			assertThrows(UnsupportedOperationException.class,
					() -> LogRegistry.decode(nested.logTypeId, 1, ByteBuffer.encode(key)));
			assertEquals(key, table.decodeKey(table.encodeKey(key)));
			PageChange copy = null;
			for (var bytes : records) {
				var input = ByteBuffer.Wrap(bytes);
				var change = new Changes.Record(table);
				change.decode(input);
				assertTrue(input.isEmpty());
				copy = (PageChange)change.apply(copy);
			}
			assertEquals(cursor, Objects.requireNonNull(copy).getCursor());
			assertEquals(key, copy.getHistory().get(0));
			assertEquals(next, copy.getPositions().get(key));
			assertEquals(key, copy.getCells().get(key, next));
			assertArrayEquals(expected.Copy(), ByteBuffer.encode(copy).Copy());
		} finally {
			app.stop();
		}
	}
}

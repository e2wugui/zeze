package Zeze.Transaction;

import java.util.concurrent.TimeUnit;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Json;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.CustomPayload;
import demo.Module1.SimpleFamily;
import demo.Module1.ValuePayload;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

/** 事务与替换日志在测量外建立，读路径只包含字段访问。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
public class DynamicBeanTypeIdBench {
	private BSimple payload;
	private DynamicBean special, global, custom, target, managed, replaced;
	private ByteBuffer input, output;
	private byte[] json;
	private LogDynamic log;
	private Savepoint parent;

	@Setup
	public void setup() {
		payload = new BSimple();
		payload.setInt_1(100);
		special = new ValuePayload();
		global = new SimpleFamily();
		custom = new CustomPayload();
		target = new ValuePayload();
		special.setBean(payload);
		global.setBean(payload);
		custom.setBean(payload);
		input = ByteBuffer.Allocate();
		output = ByteBuffer.Allocate();
		special.encode(input);
		json = Json.toCompactBytes(special);

		var row = new BValue();
		managed = row.getDynamic14();
		managed.setBean(payload.copy());
		replaced = row.getDynamic27();
		row.initRootInfo(new Record.RootInfo(null, new TableKey(1, 1L)), null);
		var txn = Transaction.create(new Locks());
		txn.begin();
		log = new LogDynamic(row, replaced.variableId(), replaced);
		log.setValue(payload);
		txn.putLog(log);
		parent = new Savepoint();
		if (managed.getTypeId() != 2 || replaced.getTypeId() != payload.typeId())
			throw new AssertionError();
	}

	@TearDown
	public void teardown() {
		Transaction.destroy();
	}

	@Benchmark public long defaultId() { return global.getTypeId(); }
	@Benchmark public long specialId() { return special.getTypeId(); }
	@Benchmark public long customId() { return custom.getTypeId(); }
	@Benchmark public long managedId() { return managed.getTypeId(); }
	@Benchmark public long replacedId() { return replaced.getTypeId(); }
	@Benchmark public long pair(Blackhole bh) {
		bh.consume(special.getBean());
		return special.getTypeId();
	}
	@Benchmark public boolean isEmpty() { return special.isEmpty(); }
	@Benchmark public void setBean() { target.setBean(payload); }
	@Benchmark public DynamicBean copy() { return special.copy(); }
	@Benchmark public void assign() { target.assign(special); }
	@Benchmark public ByteBuffer encode() {
		output.Reset();
		special.encode(output);
		return output;
	}
	@Benchmark public DynamicBean decode() {
		input.ReadIndex = 0;
		target.decode(input);
		return target;
	}
	@Benchmark public byte[] jsonEncode() { return Json.toCompactBytes(special); }
	@Benchmark public Object jsonDecode() { return Json.parse(json, target); }
	@Benchmark public TransactionLog merge() {
		var child = log.beginSavepoint();
		child.endSavepoint(parent);
		return child;
	}
}

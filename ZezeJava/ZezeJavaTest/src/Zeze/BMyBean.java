package Zeze;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.Logs.LogInt;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;

public class BMyBean extends Bean {
	public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BMyBean.class, new BMyBean().typeId(), BMyBean::new)
			.field(1, "i", "int").build();


	@Override
	public void decode(IByteBuffer bb) {
		int tag = bb.ReadByte();
		if (bb.ReadTagSize(tag) == 1) {
			_i = bb.ReadInt(tag);
			bb.ReadTagSize(tag = bb.ReadByte());
		} else
			_i = 0;
		bb.skipAllUnknownFields(tag);
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteTag(0, 1, IByteBuffer.INTEGER);
		bb.WriteInt(_i);
		bb.WriteByte(0);
	}

	@Override
	public BMyBean copy() {
		var copy = new BMyBean();
		copy._i = getI();
		return copy;
	}

	@Override
	protected boolean applyDeltaField(int id, int tag, IByteBuffer bb) {
		if (id != 1)
			return false;
		_i = bb.ReadInt(tag);
		return true;
	}

	public int _i;

	private static final VarHandle VH_I;

	static {
		try {
			VH_I = MethodHandles.lookup().findVarHandle(BMyBean.class, "_i", int.class);
		} catch (ReflectiveOperationException e) {
			throw Task.forceThrow(e);
		}
	}

	public final int getI() {
		var txn = Transaction.getCurrent();
		if (null == txn)
			return _i;
		LogInt log = (LogInt)txn.getLog(this.objectId() + 1);
		return (null != log) ? log.value : _i;
	}

	public final void setI(int value) {
		var txn = Transaction.getCurrent();
		Assertions.assertNotNull(txn);
		txn.putLog(new LogInt(this, 1, VH_I, value));
	}
}

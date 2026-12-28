// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

public class Resolve extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Builtin.Dbh2.Commit.BResolveResult.Data> {
    public static final int ModuleId_ = 11028;
    public static final int ProtocolId_ = -1121519737; // 3173447559
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47368072787847
    static { register(TypeId_, Resolve.class); }

    @Override
    public int getModuleId() {
        return ModuleId_;
    }

    @Override
    public int getProtocolId() {
        return ProtocolId_;
    }

    @Override
    public long getTypeId() {
        return TypeId_;
    }

    public Resolve() {
        Argument = new Zeze.Builtin.Dbh2.BBatchTid.Data();
        Result = new Zeze.Builtin.Dbh2.Commit.BResolveResult.Data();
    }

    public Resolve(Zeze.Builtin.Dbh2.BBatchTid.Data arg) {
        Argument = arg;
        Result = new Zeze.Builtin.Dbh2.Commit.BResolveResult.Data();
    }
}

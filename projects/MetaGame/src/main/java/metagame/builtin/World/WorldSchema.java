// auto-generated @formatter:off
package metagame.builtin.World;

import static Zeze.Schema.*;

public final class WorldSchema {
    public static final BeanDef $BAoiLeaves = make$BAoiLeaves();
    private static BeanDef make$BAoiLeaves() {
        return new BeanDef("metagame.builtin.World.BAoiLeaves", false, metagame.builtin.World.BAoiLeaves.TYPEID, new Factory(metagame.builtin.World.BAoiLeaves.class, metagame.builtin.World.BAoiLeaves::new), new Factory(metagame.builtin.World.BAoiLeaves.Data.class, metagame.builtin.World.BAoiLeaves.Data::new),
                java.util.List.of(new FieldDef(1, "Keys", container("list", scalar("long")))));
    }
    public static final BeanDef $BAoiOperate = make$BAoiOperate();
    private static BeanDef make$BAoiOperate() {
        return new BeanDef("metagame.builtin.World.BAoiOperate", false, metagame.builtin.World.BAoiOperate.TYPEID, new Factory(metagame.builtin.World.BAoiOperate.class, metagame.builtin.World.BAoiOperate::new), new Factory(metagame.builtin.World.BAoiOperate.Data.class, metagame.builtin.World.BAoiOperate.Data::new),
                java.util.List.of(new FieldDef(1, "OperateId", scalar("int")),
                new FieldDef(2, "Param", scalar("binary")),
                new FieldDef(3, "Children", container("map", scalar("long"), ref(() -> metagame.builtin.World.WorldSchema.$BAoiOperate)))));
    }
    public static final BeanDef $BAoiOperates = make$BAoiOperates();
    private static BeanDef make$BAoiOperates() {
        return new BeanDef("metagame.builtin.World.BAoiOperates", false, metagame.builtin.World.BAoiOperates.TYPEID, new Factory(metagame.builtin.World.BAoiOperates.class, metagame.builtin.World.BAoiOperates::new), new Factory(metagame.builtin.World.BAoiOperates.Data.class, metagame.builtin.World.BAoiOperates.Data::new),
                java.util.List.of(new FieldDef(1, "Operates", container("map", scalar("long"), ref(() -> metagame.builtin.World.WorldSchema.$BAoiOperate)))));
    }
    public static final BeanDef $BCommand = make$BCommand();
    private static BeanDef make$BCommand() {
        return new BeanDef("metagame.builtin.World.BCommand", false, metagame.builtin.World.BCommand.TYPEID, new Factory(metagame.builtin.World.BCommand.class, metagame.builtin.World.BCommand::new), new Factory(metagame.builtin.World.BCommand.Data.class, metagame.builtin.World.BCommand.Data::new),
                java.util.List.of(new FieldDef(1, "MapInstanceId", scalar("long")),
                new FieldDef(2, "CommandId", scalar("int")),
                new FieldDef(3, "Param", scalar("binary"))));
    }
    public static final BeanDef $BEnterConfirm = make$BEnterConfirm();
    private static BeanDef make$BEnterConfirm() {
        return new BeanDef("metagame.builtin.World.BEnterConfirm", false, metagame.builtin.World.BEnterConfirm.TYPEID, new Factory(metagame.builtin.World.BEnterConfirm.class, metagame.builtin.World.BEnterConfirm::new), new Factory(metagame.builtin.World.BEnterConfirm.Data.class, metagame.builtin.World.BEnterConfirm.Data::new),
                java.util.List.of(new FieldDef(1, "MapInstanceId", scalar("long"))));
    }
    public static final BeanDef $BEnterWorld = make$BEnterWorld();
    private static BeanDef make$BEnterWorld() {
        return new BeanDef("metagame.builtin.World.BEnterWorld", false, metagame.builtin.World.BEnterWorld.TYPEID, new Factory(metagame.builtin.World.BEnterWorld.class, metagame.builtin.World.BEnterWorld::new), new Factory(metagame.builtin.World.BEnterWorld.Data.class, metagame.builtin.World.BEnterWorld.Data::new),
                java.util.List.of(new FieldDef(1, "MapId", scalar("int")),
                new FieldDef(2, "MapInstanceId", scalar("long")),
                new FieldDef(3, "Position", scalar("vector3")),
                new FieldDef(4, "Direct", scalar("vector3")),
                new FieldDef(5, "PriorityData", container("list", ref(() -> metagame.builtin.World.WorldSchema.$BAoiOperates)))));
    }
    public static final BeanDef $BLoad = make$BLoad();
    private static BeanDef make$BLoad() {
        return new BeanDef("metagame.builtin.World.BLoad", false, metagame.builtin.World.BLoad.TYPEID, new Factory(metagame.builtin.World.BLoad.class, metagame.builtin.World.BLoad::new), new Factory(metagame.builtin.World.BLoad.Data.class, metagame.builtin.World.BLoad.Data::new),
                java.util.List.of(new FieldDef(1, "PlayerCount", scalar("int")),
                new FieldDef(2, "ComputeCount", scalar("long")),
                new FieldDef(3, "ComputeCountPS", scalar("long")),
                new FieldDef(4, "ComputeCountLast", scalar("long")),
                new FieldDef(5, "ComputeCountTime", scalar("long"))));
    }
    public static final BeanDef $BLoadMap = make$BLoadMap();
    private static BeanDef make$BLoadMap() {
        return new BeanDef("metagame.builtin.World.BLoadMap", false, metagame.builtin.World.BLoadMap.TYPEID, new Factory(metagame.builtin.World.BLoadMap.class, metagame.builtin.World.BLoadMap::new), new Factory(metagame.builtin.World.BLoadMap.Data.class, metagame.builtin.World.BLoadMap.Data::new),
                java.util.List.of(new FieldDef(1, "MapId", scalar("int")),
                new FieldDef(2, "LoadSum", ref(() -> metagame.builtin.World.WorldSchema.$BLoad)),
                new FieldDef(3, "Instances", container("map", scalar("long"), ref(() -> metagame.builtin.World.WorldSchema.$BLoad)))));
    }
    public static final BeanDef $BMove = make$BMove();
    private static BeanDef make$BMove() {
        return new BeanDef("metagame.builtin.World.BMove", false, metagame.builtin.World.BMove.TYPEID, new Factory(metagame.builtin.World.BMove.class, metagame.builtin.World.BMove::new), new Factory(metagame.builtin.World.BMove.Data.class, metagame.builtin.World.BMove.Data::new),
                java.util.List.of(new FieldDef(1, "Position", scalar("vector3")),
                new FieldDef(2, "Direct", scalar("vector3")),
                new FieldDef(3, "State", scalar("int")),
                new FieldDef(4, "Control", scalar("int")),
                new FieldDef(5, "Timestamp", scalar("long"))));
    }
    public static final BeanDef $BObject = make$BObject();
    private static BeanDef make$BObject() {
        return new BeanDef("metagame.builtin.World.BObject", false, metagame.builtin.World.BObject.TYPEID, new Factory(metagame.builtin.World.BObject.class, metagame.builtin.World.BObject::new), new Factory(metagame.builtin.World.BObject.Data.class, metagame.builtin.World.BObject.Data::new),
                java.util.List.of(new FieldDef(1, "Data", ref(() -> metagame.builtin.World.WorldSchema.$ObjectData)),
                new FieldDef(2, "Moving", ref(() -> metagame.builtin.World.WorldSchema.$BMove)),
                new FieldDef(3, "PlayerId", scalar("string")),
                new FieldDef(4, "LinkName", scalar("string")),
                new FieldDef(5, "LinkSid", scalar("long")),
                new FieldDef(6, "Type", scalar("int")),
                new FieldDef(7, "ConfigId", scalar("int"))));
    }
    public static final BeanDef $BServerMapKey = make$BServerMapKey();
    private static BeanDef make$BServerMapKey() {
        return new BeanDef("metagame.builtin.World.BServerMapKey", true, 0L, null, null,
                java.util.List.of(new FieldDef(1, "ServerId", scalar("int")),
                new FieldDef(2, "MapId", scalar("int"))));
    }
    public static final DynamicDef $ObjectData = make$ObjectData();
    private static DynamicDef make$ObjectData() {
        return new DynamicDef("metagame.builtin.World.ObjectData", true, true, true, java.util.List.of());
    }
    public static final TableDef $tLoad = make$tLoad();
    private static TableDef make$tLoad() {
        return new TableDef(ref(() -> metagame.builtin.World.WorldSchema.$BServerMapKey), ref(() -> metagame.builtin.World.WorldSchema.$BLoadMap), 0);
    }
}

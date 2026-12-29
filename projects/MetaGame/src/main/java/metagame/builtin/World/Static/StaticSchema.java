// auto-generated @formatter:off
package metagame.builtin.World.Static;

import static Zeze.Schema.*;

public final class StaticSchema {
    public static final BeanDef $BSwitchWorld = make$BSwitchWorld();
    private static BeanDef make$BSwitchWorld() {
        return new BeanDef("metagame.builtin.World.Static.BSwitchWorld", false, metagame.builtin.World.Static.BSwitchWorld.TYPEID, new Factory(metagame.builtin.World.Static.BSwitchWorld.class, metagame.builtin.World.Static.BSwitchWorld::new), new Factory(metagame.builtin.World.Static.BSwitchWorld.Data.class, metagame.builtin.World.Static.BSwitchWorld.Data::new),
                java.util.List.of(new FieldDef(1, "MapId", scalar("int")),
                new FieldDef(2, "FromMapId", scalar("int")),
                new FieldDef(3, "FromGateId", scalar("int"))));
    }
    public static final BeanDef $BSwitchWorldResult = make$BSwitchWorldResult();
    private static BeanDef make$BSwitchWorldResult() {
        return new BeanDef("metagame.builtin.World.Static.BSwitchWorldResult", false, metagame.builtin.World.Static.BSwitchWorldResult.TYPEID, new Factory(metagame.builtin.World.Static.BSwitchWorldResult.class, metagame.builtin.World.Static.BSwitchWorldResult::new), new Factory(metagame.builtin.World.Static.BSwitchWorldResult.Data.class, metagame.builtin.World.Static.BSwitchWorldResult.Data::new),
                java.util.List.of(new FieldDef(1, "MapInstanceId", scalar("long"))));
    }
}

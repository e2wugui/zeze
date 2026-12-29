// auto-generated @formatter:off
package metagame.builtin.TaskModule;

import static Zeze.Schema.*;

public final class TaskModuleSchema {
    public static final BeanDef $BCondition = make$BCondition();
    private static BeanDef make$BCondition() {
        return new BeanDef("metagame.builtin.TaskModule.BCondition", false, metagame.builtin.TaskModule.BCondition.TYPEID, new Factory(metagame.builtin.TaskModule.BCondition.class, metagame.builtin.TaskModule.BCondition::new), new Factory(metagame.builtin.TaskModule.BCondition.Data.class, metagame.builtin.TaskModule.BCondition.Data::new),
                java.util.List.of(new FieldDef(1, "ClassName", scalar("string")),
                new FieldDef(2, "Parameter", scalar("binary"))));
    }
    public static final BeanDef $BGetRoleTasksResult = make$BGetRoleTasksResult();
    private static BeanDef make$BGetRoleTasksResult() {
        return new BeanDef("metagame.builtin.TaskModule.BGetRoleTasksResult", false, metagame.builtin.TaskModule.BGetRoleTasksResult.TYPEID, new Factory(metagame.builtin.TaskModule.BGetRoleTasksResult.class, metagame.builtin.TaskModule.BGetRoleTasksResult::new), null,
                java.util.List.of(new FieldDef(1, "Tasks", container("map", scalar("int"), ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BTaskDescription)))));
    }
    public static final BeanDef $BPhase = make$BPhase();
    private static BeanDef make$BPhase() {
        return new BeanDef("metagame.builtin.TaskModule.BPhase", false, metagame.builtin.TaskModule.BPhase.TYPEID, new Factory(metagame.builtin.TaskModule.BPhase.class, metagame.builtin.TaskModule.BPhase::new), new Factory(metagame.builtin.TaskModule.BPhase.Data.class, metagame.builtin.TaskModule.BPhase.Data::new),
                java.util.List.of(new FieldDef(1, "Conditions", container("list", ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BCondition))),
                new FieldDef(2, "IndexSet", container("set", scalar("int"))),
                new FieldDef(3, "Description", scalar("string"))));
    }
    public static final BeanDef $BRoleTasks = make$BRoleTasks();
    private static BeanDef make$BRoleTasks() {
        return new BeanDef("metagame.builtin.TaskModule.BRoleTasks", false, metagame.builtin.TaskModule.BRoleTasks.TYPEID, new Factory(metagame.builtin.TaskModule.BRoleTasks.class, metagame.builtin.TaskModule.BRoleTasks::new), null,
                java.util.List.of(new FieldDef(1, "Tasks", container("map", scalar("int"), ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BTask)))));
    }
    public static final BeanDef $BTask = make$BTask();
    private static BeanDef make$BTask() {
        return new BeanDef("metagame.builtin.TaskModule.BTask", false, metagame.builtin.TaskModule.BTask.TYPEID, new Factory(metagame.builtin.TaskModule.BTask.class, metagame.builtin.TaskModule.BTask::new), new Factory(metagame.builtin.TaskModule.BTask.Data.class, metagame.builtin.TaskModule.BTask.Data::new),
                java.util.List.of(new FieldDef(1, "TaskId", scalar("int")),
                new FieldDef(2, "Phases", container("list", ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BPhase))),
                new FieldDef(3, "Conditions", container("list", ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BCondition))),
                new FieldDef(4, "IndexSet", container("set", scalar("int"))),
                new FieldDef(5, "TaskState", scalar("int")),
                new FieldDef(6, "AutoFinish", scalar("bool")),
                new FieldDef(7, "RewardId", scalar("int"))));
    }
    public static final BeanDef $BTaskConfig = make$BTaskConfig();
    private static BeanDef make$BTaskConfig() {
        return new BeanDef("metagame.builtin.TaskModule.BTaskConfig", false, metagame.builtin.TaskModule.BTaskConfig.TYPEID, new Factory(metagame.builtin.TaskModule.BTaskConfig.class, metagame.builtin.TaskModule.BTaskConfig::new), new Factory(metagame.builtin.TaskModule.BTaskConfig.Data.class, metagame.builtin.TaskModule.BTaskConfig.Data::new),
                java.util.List.of(new FieldDef(1, "TaskId", scalar("int")),
                new FieldDef(2, "PreposeTasks", container("set", scalar("int"))),
                new FieldDef(3, "FollowTasks", container("set", scalar("int"))),
                new FieldDef(4, "AcceptNpc", scalar("int")),
                new FieldDef(5, "FinishNpc", scalar("int")),
                new FieldDef(6, "ExtendData", ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$TaskExtension)),
                new FieldDef(7, "TaskConditions", ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BTask)),
                new FieldDef(8, "PreposeRequired", scalar("int")),
                new FieldDef(9, "Repeatable", scalar("bool"))));
    }
    public static final BeanDef $BTaskDescription = make$BTaskDescription();
    private static BeanDef make$BTaskDescription() {
        return new BeanDef("metagame.builtin.TaskModule.BTaskDescription", false, metagame.builtin.TaskModule.BTaskDescription.TYPEID, new Factory(metagame.builtin.TaskModule.BTaskDescription.class, metagame.builtin.TaskModule.BTaskDescription::new), null,
                java.util.List.of(new FieldDef(1, "TaskId", scalar("int")),
                new FieldDef(2, "TaskState", scalar("int")),
                new FieldDef(3, "PhaseDescription", scalar("string")),
                new FieldDef(4, "PhaseConditions", container("list", scalar("string"))),
                new FieldDef(5, "Conditions", container("list", scalar("string"))),
                new FieldDef(6, "RewardId", scalar("int")),
                new FieldDef(7, "RewardType", scalar("int")),
                new FieldDef(8, "RewardParam", scalar("binary"))));
    }
    public static final BeanDef $BTaskId = make$BTaskId();
    private static BeanDef make$BTaskId() {
        return new BeanDef("metagame.builtin.TaskModule.BTaskId", false, metagame.builtin.TaskModule.BTaskId.TYPEID, new Factory(metagame.builtin.TaskModule.BTaskId.class, metagame.builtin.TaskModule.BTaskId::new), null,
                java.util.List.of(new FieldDef(1, "TaskId", scalar("int"))));
    }
    public static final BeanDef $BTaskSet = make$BTaskSet();
    private static BeanDef make$BTaskSet() {
        return new BeanDef("metagame.builtin.TaskModule.BTaskSet", false, metagame.builtin.TaskModule.BTaskSet.TYPEID, new Factory(metagame.builtin.TaskModule.BTaskSet.class, metagame.builtin.TaskModule.BTaskSet::new), new Factory(metagame.builtin.TaskModule.BTaskSet.Data.class, metagame.builtin.TaskModule.BTaskSet.Data::new),
                java.util.List.of(new FieldDef(1, "TaskIds", container("set", scalar("int")))));
    }
    public static final DynamicDef $TaskExtension = make$TaskExtension();
    private static DynamicDef make$TaskExtension() {
        return new DynamicDef("metagame.builtin.TaskModule.TaskExtension", true, true, true, java.util.List.of());
    }
    public static final TableDef $tRoleTasks = make$tRoleTasks();
    private static TableDef make$tRoleTasks() {
        return new TableDef(scalar("long"), ref(() -> metagame.builtin.TaskModule.TaskModuleSchema.$BRoleTasks), 0);
    }
}

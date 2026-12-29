// auto-generated @formatter:off
package Game.Skill;

public final class SkillExtra extends Zeze.Transaction.DynamicBean.Typed<SkillExtra> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Game.Skill.SkillExtra").bean()
            .candidate(5301582953788202231L, BSkillAttackExtra.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

    public static final long TYPEID_Game_Skill_BSkillAttackExtra = 5301582953788202231L;

    public SkillExtra() {
        this(0);
    }

    public SkillExtra(int variableId) {
        super(variableId);
    }

    private SkillExtra(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new SkillExtra(variableId(), value);
    }

    @Override
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}

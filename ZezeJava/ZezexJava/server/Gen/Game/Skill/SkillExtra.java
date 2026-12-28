// auto-generated @formatter:off
package Game.Skill;

import org.jspecify.annotations.Nullable;

public final class SkillExtra extends Zeze.Transaction.DynamicBean.Typed<SkillExtra> {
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
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 5301582953788202231L)
            return 5301582953788202231L; // Game.Skill.BSkillAttackExtra
        throw new UnsupportedOperationException("Unknown Bean! dynamic@Game.Skill.SkillExtra:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 5301582953788202231L)
            return new Game.Skill.BSkillAttackExtra();
        return null;
    }
}

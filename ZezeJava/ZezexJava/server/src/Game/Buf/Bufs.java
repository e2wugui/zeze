package Game.Buf;

import org.jspecify.annotations.Nullable;

public class Bufs implements IBufs {
	private final ModuleBuf module;
	private final long roleId;
	private final BBufs bean;

	public long getRoleId() {
		return roleId;
	}

	Bufs(ModuleBuf module, long roleId, BBufs bean) {
		this.module = module;
		this.roleId = roleId;
		this.bean = bean;
	}

	@Override
	public @Nullable IBuf getBuf(int id) {
		var bBuf = bean.getBufs().get(id);
		if (null != bBuf) {
			var extraTypeId = bBuf.getExtra().getTypeId();
			if (extraTypeId == BBufExtra.TYPEID)
				return new BufExtra(bBuf, (BBufExtra)bBuf.getExtra().getBean());
			throw new RuntimeException("unknown extra");
		}
		return null;
	}

	public final void detach(int id) {
		var old = bean.getBufs().remove(id);
		if (old != null) {
			module.cancelExpiry(old);
			module.recalculate(roleId);
		}
	}

	public final void attach(int id) {
		// config: create Buf by id.
		BBuf buf = new BBuf();
		buf.setId(id);
		buf.setAttachTime(System.currentTimeMillis());
		buf.setContinueTime(3600 * 1000); // 1 hour
		buf.setExtra(new BBufExtra());

		(new BufExtra(buf, buf.getExtra_Game_Buf_BBufExtra())).Attach(this);
	}

	public final void attach(Buf buf) {
		// config: conflict 等
		var old = bean.getBufs().put(buf.getId(), buf.getBean());
		if (old != null)
			module.cancelExpiry(old);
		module.scheduleExpiry(roleId, buf.getBean());
		module.recalculate(roleId);
	}

	@Override
	public void calculateFighter(Game.Fight.IFighter fighter) {
		for (var bufId : bean.getBufs().keySet()) {
			var buf = getBuf(bufId);
			if (null != buf)
				buf.calculateFighter(fighter);
		}
	}
}

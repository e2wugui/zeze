package Game.Buf;

import java.util.Objects;
import Zeze.Builtin.Timer.BTimer;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Game.OnlineSpec;
import Zeze.Transaction.*;
import Game.*;
import Zeze.Transaction.Collections.Map2Change;

public class ModuleBuf extends AbstractModule {
	private final BufChangeListener listener = new BufChangeListener(App, "Game.Buf.Bufs");

	public final void Start(App app) {
		_tbufs.getChangeListenerMap().addListener(listener);
	}

	public final void Stop(App app) {
		_tbufs.getChangeListenerMap().removeListener(listener);
	}

	void recalculate(long roleId) {
		App.Game_Fight.StartCalculateFighter(roleId);
	}

	void cancelExpiry(BBuf buf) {
		if (!buf.getExpiryTimerId().isEmpty())
			App.Zeze.getTimer().cancel(buf.getExpiryTimerId());
	}

	// 记录与定时器同事务提交。跨服替换时即使时间戳相同也能识别旧回调。
	void scheduleExpiry(long roleId, BBuf buf) {
		scheduleExpiry(roleId, buf, buf.getContinueTime());
	}

	private void scheduleExpiry(long roleId, BBuf buf, long delay) {
		var data = new BBuffExpiry();
		data.setRoleId(roleId);
		data.setBufId(buf.getId());
		buf.setExpiryTimerId(App.Zeze.getTimer().schedule(TimerSpec.ofDelay(delay).times(1),
				Expire.class, data));
	}

	public static final class Expire implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var app = (Game.App)Objects.requireNonNull(context.timer.getZeze().getAppBase());
			var data = (BBuffExpiry)Objects.requireNonNull(context.customData);
			var module = app.Game_Buf;
			var record = module._tbufs.get(data.getRoleId());
			if (record == null)
				return;
			var current = record.getBufs().get(data.getBufId());
			if (current != null && context.timerId.equals(current.getExpiryTimerId()))
				new Bufs(module, data.getRoleId(), record).detach(data.getBufId());
		}

		@Override
		public void onTimerCancel(BTimer timer) {
			// 回调异常时 Timer 也会取消任务。正常移除或替换已先修改记录，只有仍引用旧任务才需补排。
			var transaction = Objects.requireNonNull(Transaction.getCurrent());
			var procedure = Objects.requireNonNull(transaction.getTopProcedure());
			var app = (Game.App)Objects.requireNonNull(procedure.getZeze().getAppBase());
			var data = (BBuffExpiry)timer.getCustomData().getBean();
			var record = app.Game_Buf._tbufs.get(data.getRoleId());
			if (record == null)
				return;
			var current = record.getBufs().get(data.getBufId());
			if (current != null && timer.getTimerName().equals(current.getExpiryTimerId())) {
				long elapsed = System.currentTimeMillis() - current.getAttachTime();
				app.Game_Buf.scheduleExpiry(data.getRoleId(), current, Math.max(1000, current.getContinueTime() - elapsed));
			}
		}
	}

	private static class BufChangeListener implements ChangeListener {
		private final Game.App app;
		private final String Name;

		public final String getName() {
			return Name;
		}

		public BufChangeListener(Game.App app, String name) {
			this.app = app;
			Name = name;
		}

		@Override
		public final void OnChanged(Object key, Changes.Record c) {
			switch (c.getState()) {
			case Changes.Record.Put:
				// 记录改变，通知全部。
				BBufs record = (BBufs)c.getValue();

				SChanged changed1 = new SChanged();
				changed1.Argument.setChangeTag(BBufChanged.ChangeTagRecordChanged);
				changed1.Argument.getReplace().putAll(Objects.requireNonNull(record).getBufs());

				OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed1);
				break;
			case Changes.Record.Edit:
				// 增量变化，通知变更。
				@SuppressWarnings("unchecked")
				var notemap2 = (Map2Change<Integer, BBuf>)c.getVariableChange(tbufs.VAR_Bufs);
				if (null != notemap2) {
					SChanged changed2 = new SChanged();
					changed2.Argument.setChangeTag(BBufChanged.ChangeTagNormalChanged);
					var replacements = changed2.Argument.getReplace();
					notemap2.forEachModified(replacements::put, changed2.Argument.getRemove()::add);
					notemap2.forEachChanged((k, value, child) -> replacements.put(k, value));
					OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed2);
				}
				break;
			case Changes.Record.Remove:
				SChanged changed3 = new SChanged();
				changed3.Argument.setChangeTag(BBufChanged.ChangeTagRecordIsRemoved);
				OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed3);
				break;
			}
		}
	}

	// 如果宠物什么的如果也有buf，看情况处理：
	// 统一存到一个表格中（使用BFighetId），或者分开存储。
	// 【建议分开处理】。
	public final Bufs getBufs(long roleId) {
		return new Bufs(this, roleId, _tbufs.getOrAdd(roleId));
	}

	// ZEZE_FILE_CHUNK {{{ GEN MODULE @formatter:off
    public ModuleBuf(Game.App app) {
        super(app);
    }
	// ZEZE_FILE_CHUNK }}} GEN MODULE @formatter:on
}

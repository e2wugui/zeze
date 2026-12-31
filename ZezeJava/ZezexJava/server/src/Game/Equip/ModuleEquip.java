package Game.Equip;

import org.jspecify.annotations.Nullable;
import java.util.Objects;
import Game.Fight.*;
import Zeze.Arch.ProviderUserSession;
import Zeze.Game.OnlineSpec;
import Zeze.Transaction.*;
import Game.*;
import Zeze.Transaction.Collections.Map2Change;

public final class ModuleEquip extends AbstractModule {
	public void Start(App app) {
		_tequip.getChangeListenerMap().addListener(new ItemsChangeListener(app));
	}

	public void Stop(App app) {
	}

	private static class ItemsChangeListener implements ChangeListener {
		private static final String Name = "Game.Equip.Items";
		private final Game.App app;

		ItemsChangeListener(Game.App app) {
			this.app = app;
		}

		public static String getName() {
			return Name;
		}

		@Override
		public final void OnChanged(Object key, Changes.Record c) {
			switch (c.getState()) {
			case Changes.Record.Put:
				// 记录改变，通知全部。
				BEquips bequips = (BEquips)c.getValue();

				SEquipement changed = new SEquipement();
				changed.Argument.setChangeTag(BChangedResult.ChangeTagRecordChanged);
				changed.Argument.getItemsReplace().putAll(Objects.requireNonNull(bequips).getItems());

				OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed);
				break;
			case Changes.Record.Edit:
				// 增量变化，通知变更。
				@SuppressWarnings("unchecked")
				var notemap2 = (Map2Change<Integer, BItem>)c.getVariableChange(tequip.VAR_Items);
				if (null != notemap2) {
					SEquipement changed2 = new SEquipement();
					changed2.Argument.setChangeTag(BChangedResult.ChangeTagNormalChanged);
					var replacements = changed2.Argument.getItemsReplace();
					notemap2.forEachModified(replacements::put, changed2.Argument.getItemsRemove()::add);
					notemap2.forEachChanged((k, value, child) -> replacements.put(k, value));
					OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed2);
				}
				break;
			case Changes.Record.Remove:
				SEquipement changed3 = new SEquipement();
				changed3.Argument.setChangeTag(BChangedResult.ChangeTagRecordIsRemoved);
				OnlineSpec.ofReliableNotify(Objects.requireNonNull(app.Provider.getOnline()), (Long)key, getName()).send(changed3);
				break;
			}
		}
	}

	public int GetEquipPosition(int itemId) {
		return 0;
		// 如果装备可以穿到多个位置，则需要选择其中的一个位置返回。
		// 比如戒指，优先返回空的位置，都不为空（可能的规则）返回等级低的位置。
		// 如果物品不能装备到身上的话，返回错误(-1).
		//return -1;
	}
	// 装备只有装上取下两个操作，没有公开的需求，先不提供包装类了。

	@Override
	protected long ProcessEquipementRequest(Equipement rpc) throws Exception {
		var session = ProviderUserSession.get(rpc);
		/*
		Game.Bag.Bag bag = App.Game_Bag.GetBag(session.getRoleId().longValue());
		var bItem = bag.getItems().get(rpc.Argument.getBagPos());
		if (null != bItem) {
			int equipPos = GetEquipPosition(bItem.getId());
			if (equipPos < 0) {
				return errorCode(ResultCodeCannotEquip);
			}

			BEquips equips = _tequip.getOrAdd(session.getRoleId().longValue());
			Game.Bag.BItem bEquipAdd;
			var eItem = equips.getItems().get(equipPos);
			if (null != eItem) {
				// 装备目标位置已经存在装备，交换。
				// 先都删除，这样就能在原位置上交换的装备，否则对于包裹可能加到其他位置。
				equips.getItems().remove(equipPos);
				bag.Remove(rpc.Argument.getBagPos(), bItem.getId(), 1);

				Game.Bag.BItem tempVar = new Game.Bag.BItem();
				tempVar.setId(eItem.getId());
				tempVar.setNumber(1);
				tempVar.setExtra(eItem.getExtra_Game_Equip_BEquipExtra().Copy());
				bag.Add(rpc.Argument.getBagPos(), tempVar);
			}
			else {
				// 装备目标位置为空
				bag.Remove(rpc.Argument.getBagPos(), bItem.getId(), 1);
			}
			bEquipAdd = new BItem();
			bEquipAdd.setId(bItem.getId());
			bEquipAdd.setNumber(1);
			bEquipAdd.setExtra(bItem.getExtra_Game_Equip_BEquipExtra().Copy());
			equips.getItems().put(equipPos, bEquipAdd);
			session.respond(rpc);
			return Procedure.Success;
		}
		*/
		return errorCode(ResultCodeItemNotFound);
	}

	@Override
	protected long ProcessUnequipementRequest(Unequipement rpc) throws Exception {
		var session = ProviderUserSession.get(rpc);
		/*
		BEquips equips = _tequip.getOrAdd(session.getRoleId().longValue());
		var eItem = equips.getItems().get(rpc.Argument.getEquipPos());
		if (null != eItem) {
			equips.getItems().remove(rpc.Argument.getEquipPos());
			var bag = App.Game_Bag.GetBag(session.getRoleId().longValue());
			var bItemAdd = new Game.Bag.BItem();
			bItemAdd.setId(eItem.getId());
			bItemAdd.setNumber(1);
			bItemAdd.setExtra((BEquipExtra)eItem.getExtra().getBean().copy());
			if (0 != bag.Add(-1, bItemAdd)) {
				return errorCode(ResultCodeBagIsFull); // bag is full
			}
			session.respond(rpc);
			return Procedure.Success;
		}
		*/
		return errorCode(ResultCodeEquipNotFound);
	}

	public Game.Item.@Nullable IItem getEquipItem(long roleId, int position) {
		BEquips equips = _tequip.getOrAdd(roleId);
		return getEquipItem(equips, position);
	}

	public Game.Item.@Nullable IItem getEquipItem(BEquips equips, int position) {
		var equip = equips.getItems().get(position);
		if (null != equip) {
			var extraTypeId = equip.getExtra().getBean().typeId();
			if (extraTypeId == BEquipExtra.TYPEID)
				return new Equip(equip, (BEquipExtra)equip.getExtra().getBean());
			throw new RuntimeException("unknown extra");
		}
		return null;
	}

	public void calculateFighter(IFighter fighter) {
		// 加上getId()以后才能用。
		/*
		if (fighter.getId().getType() != BFighterId.TypeRole) {
			return;
		}

		BEquips equips = _tequip.getOrAdd(fighter.getId().getInstanceId());
		for (var pos : equips.getItems().keySet()) {
			var equip = getEquipItem(equips, pos);
			if (null != equip)
				equip.calculateFighter(fighter);
		}
		*/
	}

	@Override
	protected long ProcessReportLoginRequest(Game.Equip.ReportLogin r) {
		var session = ProviderUserSession.get(r);
		var roleId = session.getRoleId();
		if (roleId == null || roleId != r.Argument.getRoleId())
			return Procedure.LogicError;
		session.respond(r);
		return 0;
	}

	// ZEZE_FILE_CHUNK {{{ GEN MODULE @formatter:off
    public ModuleEquip(Game.App app) {
        super(app);
    }
	// ZEZE_FILE_CHUNK }}} GEN MODULE @formatter:on
}

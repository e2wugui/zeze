package Benchmark.codec;

import Zeze.Arch.Beans.BSend;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import codecbench.zeze.BAttribute;
import codecbench.zeze.BEquipment;
import codecbench.zeze.BItem;
import codecbench.zeze.BMove;
import codecbench.zeze.BPlayerData;
import codecbench.zeze.BSkill;

/**
 * 实验性精确大小预计算（仅存在于基准代码，不修改 Zeze 框架）。
 * 严格镜像 Zeze 的 Tag delta、缺省字段省略、变长整数、列表头与结尾 0 字节编码规则。
 */
public final class ZezeExactSize {
	private ZezeExactSize() {
	}

	private static int tagSize(int lastVarId, int varId) {
		int deltaId = varId - lastVarId;
		return deltaId < 0xf ? 1 : 1 + ByteBuffer.WriteUIntSize(deltaId - 0xf);
	}

	private static int listTypeSize(int listSize) {
		return listSize < 0xf ? 1 : 1 + ByteBuffer.WriteUIntSize(listSize - 0xf);
	}

	public static int exactSize(BMove m) {
		int size = 1; // 结尾 0
		int last = 0;
		long roleId = m.getRoleId();
		if (roleId != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(roleId);
			last = 1;
		}
		int x = m.getX();
		if (x != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(x);
			last = 2;
		}
		int y = m.getY();
		if (y != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(y);
			last = 3;
		}
		int z = m.getZ();
		if (z != 0) {
			size += tagSize(last, 4) + ByteBuffer.WriteLongSize(z);
			last = 4;
		}
		int dir = m.getDirection();
		if (dir != 0) {
			size += tagSize(last, 5) + ByteBuffer.WriteLongSize(dir);
			last = 5;
		}
		int speed = m.getSpeed();
		if (speed != 0) {
			size += tagSize(last, 6) + ByteBuffer.WriteLongSize(speed);
			last = 6;
		}
		long ts = m.getTimestamp();
		if (ts != 0) {
			size += tagSize(last, 7) + ByteBuffer.WriteLongSize(ts);
		}
		return size;
	}

	public static int exactSize(BMove.Data m) {
		int size = 1;
		int last = 0;
		long roleId = m.getRoleId();
		if (roleId != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(roleId);
			last = 1;
		}
		int x = m.getX();
		if (x != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(x);
			last = 2;
		}
		int y = m.getY();
		if (y != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(y);
			last = 3;
		}
		int z = m.getZ();
		if (z != 0) {
			size += tagSize(last, 4) + ByteBuffer.WriteLongSize(z);
			last = 4;
		}
		int dir = m.getDirection();
		if (dir != 0) {
			size += tagSize(last, 5) + ByteBuffer.WriteLongSize(dir);
			last = 5;
		}
		int speed = m.getSpeed();
		if (speed != 0) {
			size += tagSize(last, 6) + ByteBuffer.WriteLongSize(speed);
			last = 6;
		}
		long ts = m.getTimestamp();
		if (ts != 0) {
			size += tagSize(last, 7) + ByteBuffer.WriteLongSize(ts);
		}
		return size;
	}

	public static int exactSize(BSend s) {
		int size = 1;
		int last = 0;
		var sids = s.getLinkSids();
		int n = sids.size();
		if (n != 0) {
			size += tagSize(last, 1) + listTypeSize(n);
			for (int i = 0; i < n; i++)
				size += ByteBuffer.WriteLongSize(sids.get(i));
			last = 1;
		}
		long protocolType = s.getProtocolType();
		if (protocolType != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(protocolType);
			last = 2;
		}
		int dataLen = s.getProtocolWholeData().size();
		if (dataLen != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteUIntSize(dataLen) + dataLen;
		}
		return size;
	}

	private static int exactSizeAttr(BAttribute a) {
		int size = 1;
		int last = 0;
		int type = a.getType();
		if (type != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(type);
			last = 1;
		}
		long value = a.getValue();
		if (value != 0)
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(value);
		return size;
	}

	private static int exactSizeAttr(BAttribute.Data a) {
		int size = 1;
		int last = 0;
		int type = a.getType();
		if (type != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(type);
			last = 1;
		}
		long value = a.getValue();
		if (value != 0)
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(value);
		return size;
	}

	private static int exactSizeItem(BItem item) {
		int size = 1;
		int last = 0;
		long id = item.getId();
		if (id != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(id);
			last = 1;
		}
		int templateId = item.getTemplateId();
		if (templateId != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(templateId);
			last = 2;
		}
		int count = item.getCount();
		if (count != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(count);
			last = 3;
		}
		var attrs = item.getAttributes();
		int n = attrs.size();
		if (n != 0) {
			size += tagSize(last, 4) + listTypeSize(n);
			for (int i = 0; i < n; i++)
				size += exactSizeAttr(attrs.get(i));
		}
		return size;
	}

	private static int exactSizeItem(BItem.Data item) {
		int size = 1;
		int last = 0;
		long id = item.getId();
		if (id != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(id);
			last = 1;
		}
		int templateId = item.getTemplateId();
		if (templateId != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(templateId);
			last = 2;
		}
		int count = item.getCount();
		if (count != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(count);
			last = 3;
		}
		var attrs = item.getAttributes();
		int n = attrs.size();
		if (n != 0) {
			size += tagSize(last, 4) + listTypeSize(n);
			for (int i = 0; i < n; i++)
				size += exactSizeAttr(attrs.get(i));
		}
		return size;
	}

	private static int exactSizeSkill(BSkill s) {
		int size = 1;
		int last = 0;
		int id = s.getId();
		if (id != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(id);
			last = 1;
		}
		int level = s.getLevel();
		if (level != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(level);
			last = 2;
		}
		long cd = s.getCooldownEnd();
		if (cd != 0)
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(cd);
		return size;
	}

	private static int exactSizeSkill(BSkill.Data s) {
		int size = 1;
		int last = 0;
		int id = s.getId();
		if (id != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(id);
			last = 1;
		}
		int level = s.getLevel();
		if (level != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(level);
			last = 2;
		}
		long cd = s.getCooldownEnd();
		if (cd != 0)
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(cd);
		return size;
	}

	private static int exactSizeEquip(BEquipment e) {
		int size = 1;
		int last = 0;
		int slot = e.getSlot();
		if (slot != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(slot);
			last = 1;
		}
		long itemId = e.getItemId();
		if (itemId != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(itemId);
			last = 2;
		}
		int templateId = e.getTemplateId();
		if (templateId != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(templateId);
			last = 3;
		}
		int enhance = e.getEnhanceLevel();
		if (enhance != 0)
			size += tagSize(last, 4) + ByteBuffer.WriteLongSize(enhance);
		return size;
	}

	private static int exactSizeEquip(BEquipment.Data e) {
		int size = 1;
		int last = 0;
		int slot = e.getSlot();
		if (slot != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(slot);
			last = 1;
		}
		long itemId = e.getItemId();
		if (itemId != 0) {
			size += tagSize(last, 2) + ByteBuffer.WriteLongSize(itemId);
			last = 2;
		}
		int templateId = e.getTemplateId();
		if (templateId != 0) {
			size += tagSize(last, 3) + ByteBuffer.WriteLongSize(templateId);
			last = 3;
		}
		int enhance = e.getEnhanceLevel();
		if (enhance != 0)
			size += tagSize(last, 4) + ByteBuffer.WriteLongSize(enhance);
		return size;
	}

	public static int exactSize(BPlayerData p) {
		int size = 1;
		int last = 0;
		long roleId = p.getRoleId();
		if (roleId != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(roleId);
			last = 1;
		}
		String name = p.getName();
		if (!name.isEmpty()) {
			int utf8 = ByteBuffer.utf8Size(name);
			size += tagSize(last, 2) + ByteBuffer.WriteUIntSize(utf8) + utf8;
			last = 2;
		}
		var items = p.getItems();
		int itemCount = items.size();
		if (itemCount != 0) {
			size += tagSize(last, 3) + listTypeSize(itemCount);
			for (int i = 0; i < itemCount; i++)
				size += exactSizeItem(items.get(i));
			last = 3;
		}
		var skills = p.getSkills();
		int skillCount = skills.size();
		if (skillCount != 0) {
			size += tagSize(last, 4) + listTypeSize(skillCount);
			for (int i = 0; i < skillCount; i++)
				size += exactSizeSkill(skills.get(i));
			last = 4;
		}
		var equips = p.getEquips();
		int equipCount = equips.size();
		if (equipCount != 0) {
			size += tagSize(last, 5) + listTypeSize(equipCount);
			for (int i = 0; i < equipCount; i++)
				size += exactSizeEquip(equips.get(i));
		}
		return size;
	}

	public static int exactSize(BPlayerData.Data p) {
		int size = 1;
		int last = 0;
		long roleId = p.getRoleId();
		if (roleId != 0) {
			size += tagSize(last, 1) + ByteBuffer.WriteLongSize(roleId);
			last = 1;
		}
		String name = p.getName();
		if (!name.isEmpty()) {
			int utf8 = ByteBuffer.utf8Size(name);
			size += tagSize(last, 2) + ByteBuffer.WriteUIntSize(utf8) + utf8;
			last = 2;
		}
		var items = p.getItems();
		int itemCount = items.size();
		if (itemCount != 0) {
			size += tagSize(last, 3) + listTypeSize(itemCount);
			for (int i = 0; i < itemCount; i++)
				size += exactSizeItem(items.get(i));
			last = 3;
		}
		var skills = p.getSkills();
		int skillCount = skills.size();
		if (skillCount != 0) {
			size += tagSize(last, 4) + listTypeSize(skillCount);
			for (int i = 0; i < skillCount; i++)
				size += exactSizeSkill(skills.get(i));
			last = 4;
		}
		var equips = p.getEquips();
		int equipCount = equips.size();
		if (equipCount != 0) {
			size += tagSize(last, 5) + listTypeSize(equipCount);
			for (int i = 0; i < equipCount; i++)
				size += exactSizeEquip(equips.get(i));
		}
		return size;
	}

	public static ByteBuffer encodeExact(Encodable obj, int exactSize) {
		var bb = ByteBuffer.Allocate(exactSize);
		obj.encode(bb);
		return bb;
	}
}

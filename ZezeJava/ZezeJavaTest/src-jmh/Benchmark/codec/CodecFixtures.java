package Benchmark.codec;

import Zeze.Arch.Beans.BSend;
import Zeze.Net.Binary;
import codecbench.zeze.BAttribute;
import codecbench.zeze.BEquipment;
import codecbench.zeze.BItem;
import codecbench.zeze.BMove;
import codecbench.zeze.BPlayerData;
import codecbench.zeze.BSkill;
import com.google.flatbuffers.FlatBufferBuilder;
import com.google.protobuf.ByteString;

import java.nio.ByteBuffer;

/** 跨框架序列化基准共用的中立原始数据、对象构建器、FlatBuffers 物化器与校验和函数。 */
public final class CodecFixtures {
	public static final int[] SEND_SIZES = {0, 64, 100, 1024, 16384, 65536, 131072};
	public static final long[] DEFAULT_LINK_SIDS = {10001L, 10002L, 10003L, 10004L};
	public static final long DEFAULT_PROTOCOL_TYPE = 0x0001_0000_0000_002AL;

	private CodecFixtures() {
	}

	public enum PlayerScale {
		SMALL(10, 4, 6, 4, "Zeze玩家123"),
		MEDIUM(100, 8, 16, 8, "Zeze玩家123_中规模测试"),
		LARGE(1000, 16, 32, 12, "Zeze玩家123_大规模背包测试");

		public final int itemCount;
		public final int attrPerItem;
		public final int skillCount;
		public final int equipCount;
		public final String name;

		PlayerScale(int itemCount, int attrPerItem, int skillCount, int equipCount, String name) {
			this.itemCount = itemCount;
			this.attrPerItem = attrPerItem;
			this.skillCount = skillCount;
			this.equipCount = equipCount;
			this.name = name;
		}
	}

	public static final class RawMove {
		public final long roleId;
		public final int x;
		public final int y;
		public final int z;
		public final int direction;
		public final int speed;
		public final long timestamp;

		public RawMove(long roleId, int x, int y, int z, int direction, int speed, long timestamp) {
			this.roleId = roleId;
			this.x = x;
			this.y = y;
			this.z = z;
			this.direction = direction;
			this.speed = speed;
			this.timestamp = timestamp;
		}
	}

	public static final class RawSend {
		public final long[] linkSids;
		public final long protocolType;
		public final byte[] payload;

		public RawSend(long[] linkSids, long protocolType, byte[] payload) {
			this.linkSids = linkSids;
			this.protocolType = protocolType;
			this.payload = payload;
		}
	}

	public static final class RawAttribute {
		public final int type;
		public final long value;

		public RawAttribute(int type, long value) {
			this.type = type;
			this.value = value;
		}
	}

	public static final class RawItem {
		public final long id;
		public final int templateId;
		public final int count;
		public final RawAttribute[] attributes;

		public RawItem(long id, int templateId, int count, RawAttribute[] attributes) {
			this.id = id;
			this.templateId = templateId;
			this.count = count;
			this.attributes = attributes;
		}
	}

	public static final class RawSkill {
		public final int id;
		public final int level;
		public final long cooldownEnd;

		public RawSkill(int id, int level, long cooldownEnd) {
			this.id = id;
			this.level = level;
			this.cooldownEnd = cooldownEnd;
		}
	}

	public static final class RawEquipment {
		public final int slot;
		public final long itemId;
		public final int templateId;
		public final int enhanceLevel;

		public RawEquipment(int slot, long itemId, int templateId, int enhanceLevel) {
			this.slot = slot;
			this.itemId = itemId;
			this.templateId = templateId;
			this.enhanceLevel = enhanceLevel;
		}
	}

	public static final class RawPlayerData {
		public final long roleId;
		public final String name;
		public final RawItem[] items;
		public final RawSkill[] skills;
		public final RawEquipment[] equips;

		public RawPlayerData(long roleId, String name, RawItem[] items, RawSkill[] skills, RawEquipment[] equips) {
			this.roleId = roleId;
			this.name = name;
			this.items = items;
			this.skills = skills;
			this.equips = equips;
		}
	}

	// ---- Fixtures ----

	public static RawMove defaultMove() {
		return new RawMove(
				100_000_012_345L,
				-12345,
				678,
				-98765,
				275,
				420,
				1_735_000_000_000L
		);
	}

	public static RawSend createSend(int size, int seed) {
		byte[] payload = new byte[size];
		for (int i = 0; i < size; i++)
			payload[i] = (byte)((i * 31 + seed * 17 + 7) & 0xFF);
		return new RawSend(DEFAULT_LINK_SIDS.clone(), DEFAULT_PROTOCOL_TYPE, payload);
	}

	public static RawPlayerData createPlayerData(PlayerScale scale) {
		RawItem[] items = new RawItem[scale.itemCount];
		for (int i = 0; i < scale.itemCount; i++) {
			RawAttribute[] attrs = new RawAttribute[scale.attrPerItem];
			for (int j = 0; j < scale.attrPerItem; j++) {
				int type = j + 1;
				long value = (j % 3 == 0) ? -(i * 10L + j + 1) : (i * 100L + j * 13L + 5);
				attrs[j] = new RawAttribute(type, value);
			}
			items[i] = new RawItem(900_000_000L + i, 2000 + (i % 500), (i % 99) + 1, attrs);
		}
		RawSkill[] skills = new RawSkill[scale.skillCount];
		for (int i = 0; i < scale.skillCount; i++)
			skills[i] = new RawSkill(1000 + i, (i % 10) + 1, 1_735_000_100_000L + i * 500L);
		RawEquipment[] equips = new RawEquipment[scale.equipCount];
		for (int i = 0; i < scale.equipCount; i++)
			equips[i] = new RawEquipment(i + 1, 800_000_000L + i, 5000 + i, i % 15);
		return new RawPlayerData(100_000_012_345L, scale.name, items, skills, equips);
	}

	// ---- Builders: Move ----

	public static BMove buildZezeMoveBean(RawMove r) {
		var b = new BMove();
		b.setRoleId(r.roleId);
		b.setX(r.x);
		b.setY(r.y);
		b.setZ(r.z);
		b.setDirection(r.direction);
		b.setSpeed(r.speed);
		b.setTimestamp(r.timestamp);
		return b;
	}

	public static BMove.Data buildZezeMoveData(RawMove r) {
		var d = new BMove.Data();
		d.setRoleId(r.roleId);
		d.setX(r.x);
		d.setY(r.y);
		d.setZ(r.z);
		d.setDirection(r.direction);
		d.setSpeed(r.speed);
		d.setTimestamp(r.timestamp);
		return d;
	}

	public static codecbench.proto.Move buildProtoMove(RawMove r) {
		return codecbench.proto.Move.newBuilder()
				.setRoleId(r.roleId)
				.setX(r.x)
				.setY(r.y)
				.setZ(r.z)
				.setDirection(r.direction)
				.setSpeed(r.speed)
				.setTimestamp(r.timestamp)
				.build();
	}

	public static void encodeFlatBuffersMove(FlatBufferBuilder fb, RawMove r) {
		int root = codecbench.fb.Move.createMove(fb, r.roleId, r.x, r.y, r.z, r.direction, r.speed, r.timestamp);
		fb.finish(root);
	}

	public static RawMove materializeFlatBuffersMove(codecbench.fb.Move m) {
		return new RawMove(m.roleId(), m.x(), m.y(), m.z(), m.direction(), m.speed(), m.timestamp());
	}

	// ---- Builders: Send ----

	public static BSend buildZezeSend(RawSend r) {
		var b = new BSend(r.protocolType, new Binary(r.payload));
		var sids = b.getLinkSids();
		for (long sid : r.linkSids)
			sids.add(sid);
		return b;
	}

	public static codecbench.proto.Send buildProtoSend(RawSend r) {
		var builder = codecbench.proto.Send.newBuilder()
				.setProtocolType(r.protocolType)
				.setProtocolWholeData(ByteString.copyFrom(r.payload));
		for (long sid : r.linkSids)
			builder.addLinkSids(sid);
		return builder.build();
	}

	public static void encodeFlatBuffersSend(FlatBufferBuilder fb, RawSend r) {
		int sidsVec = codecbench.fb.Send.createLinkSidsVector(fb, r.linkSids);
		int dataVec = codecbench.fb.Send.createProtocolWholeDataVector(fb, r.payload);
		int root = codecbench.fb.Send.createSend(fb, sidsVec, r.protocolType, dataVec);
		fb.finish(root);
	}

	public static RawSend materializeFlatBuffersSend(codecbench.fb.Send s) {
		int sidLen = s.linkSidsLength();
		long[] sids = new long[sidLen];
		for (int i = 0; i < sidLen; i++)
			sids[i] = s.linkSids(i);
		int dataLen = s.protocolWholeDataLength();
		byte[] payload = new byte[dataLen];
		if (dataLen > 0) {
			ByteBuffer buf = s.protocolWholeDataAsByteBuffer();
			buf.get(payload, 0, dataLen);
		}
		return new RawSend(sids, s.protocolType(), payload);
	}

	// ---- Builders: PlayerData ----

	public static BPlayerData buildZezePlayerBean(RawPlayerData r) {
		var p = new BPlayerData();
		p.setRoleId(r.roleId);
		p.setName(r.name);
		var items = p.getItems();
		for (RawItem ri : r.items) {
			var item = new BItem();
			item.setId(ri.id);
			item.setTemplateId(ri.templateId);
			item.setCount(ri.count);
			var attrs = item.getAttributes();
			for (RawAttribute ra : ri.attributes) {
				var attr = new BAttribute();
				attr.setType(ra.type);
				attr.setValue(ra.value);
				attrs.add(attr);
			}
			items.add(item);
		}
		var skills = p.getSkills();
		for (RawSkill rs : r.skills) {
			var skill = new BSkill();
			skill.setId(rs.id);
			skill.setLevel(rs.level);
			skill.setCooldownEnd(rs.cooldownEnd);
			skills.add(skill);
		}
		var equips = p.getEquips();
		for (RawEquipment re : r.equips) {
			var equip = new BEquipment();
			equip.setSlot(re.slot);
			equip.setItemId(re.itemId);
			equip.setTemplateId(re.templateId);
			equip.setEnhanceLevel(re.enhanceLevel);
			equips.add(equip);
		}
		return p;
	}

	public static BPlayerData.Data buildZezePlayerData(RawPlayerData r) {
		var p = new BPlayerData.Data();
		p.setRoleId(r.roleId);
		p.setName(r.name);
		var items = p.getItems();
		items.ensureCapacity(r.items.length);
		for (RawItem ri : r.items) {
			var item = new BItem.Data();
			item.setId(ri.id);
			item.setTemplateId(ri.templateId);
			item.setCount(ri.count);
			var attrs = item.getAttributes();
			attrs.ensureCapacity(ri.attributes.length);
			for (RawAttribute ra : ri.attributes) {
				var attr = new BAttribute.Data();
				attr.setType(ra.type);
				attr.setValue(ra.value);
				attrs.add(attr);
			}
			items.add(item);
		}
		var skills = p.getSkills();
		skills.ensureCapacity(r.skills.length);
		for (RawSkill rs : r.skills) {
			var skill = new BSkill.Data();
			skill.setId(rs.id);
			skill.setLevel(rs.level);
			skill.setCooldownEnd(rs.cooldownEnd);
			skills.add(skill);
		}
		var equips = p.getEquips();
		equips.ensureCapacity(r.equips.length);
		for (RawEquipment re : r.equips) {
			var equip = new BEquipment.Data();
			equip.setSlot(re.slot);
			equip.setItemId(re.itemId);
			equip.setTemplateId(re.templateId);
			equip.setEnhanceLevel(re.enhanceLevel);
			equips.add(equip);
		}
		return p;
	}

	public static codecbench.proto.PlayerData buildProtoPlayerData(RawPlayerData r) {
		var pb = codecbench.proto.PlayerData.newBuilder()
				.setRoleId(r.roleId)
				.setName(r.name);
		for (RawItem ri : r.items) {
			var ib = codecbench.proto.Item.newBuilder()
					.setId(ri.id)
					.setTemplateId(ri.templateId)
					.setCount(ri.count);
			for (RawAttribute ra : ri.attributes) {
				ib.addAttributes(codecbench.proto.Attribute.newBuilder()
						.setType(ra.type)
						.setValue(ra.value)
						.build());
			}
			pb.addItems(ib.build());
		}
		for (RawSkill rs : r.skills) {
			pb.addSkills(codecbench.proto.Skill.newBuilder()
					.setId(rs.id)
					.setLevel(rs.level)
					.setCooldownEnd(rs.cooldownEnd)
					.build());
		}
		for (RawEquipment re : r.equips) {
			pb.addEquips(codecbench.proto.Equipment.newBuilder()
					.setSlot(re.slot)
					.setItemId(re.itemId)
					.setTemplateId(re.templateId)
					.setEnhanceLevel(re.enhanceLevel)
					.build());
		}
		return pb.build();
	}

	public static void encodeFlatBuffersPlayerData(FlatBufferBuilder fb, RawPlayerData r) {
		int[] itemOffsets = new int[r.items.length];
		for (int i = 0; i < r.items.length; i++) {
			RawItem ri = r.items[i];
			int[] attrOffsets = new int[ri.attributes.length];
			for (int j = 0; j < ri.attributes.length; j++) {
				RawAttribute ra = ri.attributes[j];
				attrOffsets[j] = codecbench.fb.Attribute.createAttribute(fb, ra.type, ra.value);
			}
			int attrsVec = codecbench.fb.Item.createAttributesVector(fb, attrOffsets);
			itemOffsets[i] = codecbench.fb.Item.createItem(fb, ri.id, ri.templateId, ri.count, attrsVec);
		}
		int itemsVec = codecbench.fb.PlayerData.createItemsVector(fb, itemOffsets);

		int[] skillOffsets = new int[r.skills.length];
		for (int i = 0; i < r.skills.length; i++) {
			RawSkill rs = r.skills[i];
			skillOffsets[i] = codecbench.fb.Skill.createSkill(fb, rs.id, rs.level, rs.cooldownEnd);
		}
		int skillsVec = codecbench.fb.PlayerData.createSkillsVector(fb, skillOffsets);

		int[] equipOffsets = new int[r.equips.length];
		for (int i = 0; i < r.equips.length; i++) {
			RawEquipment re = r.equips[i];
			equipOffsets[i] = codecbench.fb.Equipment.createEquipment(fb, re.slot, re.itemId, re.templateId, re.enhanceLevel);
		}
		int equipsVec = codecbench.fb.PlayerData.createEquipsVector(fb, equipOffsets);

		int nameOffset = fb.createString(r.name);
		int root = codecbench.fb.PlayerData.createPlayerData(fb, r.roleId, nameOffset, itemsVec, skillsVec, equipsVec);
		fb.finish(root);
	}

	public static RawPlayerData materializeFlatBuffersPlayerData(codecbench.fb.PlayerData p) {
		var itemObj = new codecbench.fb.Item();
		var attrObj = new codecbench.fb.Attribute();
		int itemCount = p.itemsLength();
		RawItem[] items = new RawItem[itemCount];
		for (int i = 0; i < itemCount; i++) {
			p.items(itemObj, i);
			int attrCount = itemObj.attributesLength();
			RawAttribute[] attrs = new RawAttribute[attrCount];
			for (int j = 0; j < attrCount; j++) {
				itemObj.attributes(attrObj, j);
				attrs[j] = new RawAttribute(attrObj.type(), attrObj.value());
			}
			items[i] = new RawItem(itemObj.id(), itemObj.templateId(), itemObj.count(), attrs);
		}

		var skillObj = new codecbench.fb.Skill();
		int skillCount = p.skillsLength();
		RawSkill[] skills = new RawSkill[skillCount];
		for (int i = 0; i < skillCount; i++) {
			p.skills(skillObj, i);
			skills[i] = new RawSkill(skillObj.id(), skillObj.level(), skillObj.cooldownEnd());
		}

		var equipObj = new codecbench.fb.Equipment();
		int equipCount = p.equipsLength();
		RawEquipment[] equips = new RawEquipment[equipCount];
		for (int i = 0; i < equipCount; i++) {
			p.equips(equipObj, i);
			equips[i] = new RawEquipment(equipObj.slot(), equipObj.itemId(), equipObj.templateId(), equipObj.enhanceLevel());
		}

		String name = p.name();
		return new RawPlayerData(p.roleId(), name != null ? name : "", items, skills, equips);
	}

	// ---- Deterministic Checksums (for parity verification & readAllFields) ----

	private static long mix(long h, long v) {
		return h * 31L + v;
	}

	public static long checksumMove(RawMove m) {
		long h = 17L;
		h = mix(h, m.roleId);
		h = mix(h, m.x);
		h = mix(h, m.y);
		h = mix(h, m.z);
		h = mix(h, m.direction);
		h = mix(h, m.speed);
		h = mix(h, m.timestamp);
		return h;
	}

	public static long checksumMove(BMove m) {
		long h = 17L;
		h = mix(h, m.getRoleId());
		h = mix(h, m.getX());
		h = mix(h, m.getY());
		h = mix(h, m.getZ());
		h = mix(h, m.getDirection());
		h = mix(h, m.getSpeed());
		h = mix(h, m.getTimestamp());
		return h;
	}

	public static long checksumMove(BMove.Data m) {
		long h = 17L;
		h = mix(h, m.getRoleId());
		h = mix(h, m.getX());
		h = mix(h, m.getY());
		h = mix(h, m.getZ());
		h = mix(h, m.getDirection());
		h = mix(h, m.getSpeed());
		h = mix(h, m.getTimestamp());
		return h;
	}

	public static long checksumMove(codecbench.proto.Move m) {
		long h = 17L;
		h = mix(h, m.getRoleId());
		h = mix(h, m.getX());
		h = mix(h, m.getY());
		h = mix(h, m.getZ());
		h = mix(h, m.getDirection());
		h = mix(h, m.getSpeed());
		h = mix(h, m.getTimestamp());
		return h;
	}

	public static long checksumMove(codecbench.fb.Move m) {
		long h = 17L;
		h = mix(h, m.roleId());
		h = mix(h, m.x());
		h = mix(h, m.y());
		h = mix(h, m.z());
		h = mix(h, m.direction());
		h = mix(h, m.speed());
		h = mix(h, m.timestamp());
		return h;
	}

	public static long checksumSend(RawSend s) {
		long h = 17L;
		h = mix(h, s.linkSids.length);
		for (long sid : s.linkSids)
			h = mix(h, sid);
		h = mix(h, s.protocolType);
		h = mix(h, s.payload.length);
		for (byte b : s.payload)
			h = mix(h, b);
		return h;
	}

	public static long checksumSend(BSend s) {
		long h = 17L;
		var sids = s.getLinkSids();
		h = mix(h, sids.size());
		for (int i = 0, n = sids.size(); i < n; i++)
			h = mix(h, sids.get(i));
		h = mix(h, s.getProtocolType());
		var data = s.getProtocolWholeData();
		int len = data.size();
		h = mix(h, len);
		byte[] bytes = data.bytesUnsafe();
		int off = data.getOffset();
		for (int i = 0; i < len; i++)
			h = mix(h, bytes[off + i]);
		return h;
	}

	public static long checksumSend(codecbench.proto.Send s) {
		long h = 17L;
		int sidCount = s.getLinkSidsCount();
		h = mix(h, sidCount);
		for (int i = 0; i < sidCount; i++)
			h = mix(h, s.getLinkSids(i));
		h = mix(h, s.getProtocolType());
		var data = s.getProtocolWholeData();
		int len = data.size();
		h = mix(h, len);
		for (int i = 0; i < len; i++)
			h = mix(h, data.byteAt(i));
		return h;
	}

	public static long checksumSend(codecbench.fb.Send s) {
		long h = 17L;
		int sidCount = s.linkSidsLength();
		h = mix(h, sidCount);
		for (int i = 0; i < sidCount; i++)
			h = mix(h, s.linkSids(i));
		h = mix(h, s.protocolType());
		int len = s.protocolWholeDataLength();
		h = mix(h, len);
		if (len > 0) {
			ByteBuffer buf = s.protocolWholeDataAsByteBuffer();
			int pos = buf.position();
			for (int i = 0; i < len; i++)
				h = mix(h, buf.get(pos + i));
		}
		return h;
	}

	public static long checksumPlayerData(RawPlayerData p) {
		long h = 17L;
		h = mix(h, p.roleId);
		h = mix(h, p.name.hashCode());
		h = mix(h, p.items.length);
		for (RawItem item : p.items) {
			h = mix(h, item.id);
			h = mix(h, item.templateId);
			h = mix(h, item.count);
			h = mix(h, item.attributes.length);
			for (RawAttribute attr : item.attributes) {
				h = mix(h, attr.type);
				h = mix(h, attr.value);
			}
		}
		h = mix(h, p.skills.length);
		for (RawSkill skill : p.skills) {
			h = mix(h, skill.id);
			h = mix(h, skill.level);
			h = mix(h, skill.cooldownEnd);
		}
		h = mix(h, p.equips.length);
		for (RawEquipment equip : p.equips) {
			h = mix(h, equip.slot);
			h = mix(h, equip.itemId);
			h = mix(h, equip.templateId);
			h = mix(h, equip.enhanceLevel);
		}
		return h;
	}

	public static long checksumPlayerData(BPlayerData p) {
		long h = 17L;
		h = mix(h, p.getRoleId());
		h = mix(h, p.getName().hashCode());
		var items = p.getItems();
		h = mix(h, items.size());
		for (int i = 0, n = items.size(); i < n; i++) {
			var item = items.get(i);
			h = mix(h, item.getId());
			h = mix(h, item.getTemplateId());
			h = mix(h, item.getCount());
			var attrs = item.getAttributes();
			h = mix(h, attrs.size());
			for (int j = 0, m = attrs.size(); j < m; j++) {
				var attr = attrs.get(j);
				h = mix(h, attr.getType());
				h = mix(h, attr.getValue());
			}
		}
		var skills = p.getSkills();
		h = mix(h, skills.size());
		for (int i = 0, n = skills.size(); i < n; i++) {
			var skill = skills.get(i);
			h = mix(h, skill.getId());
			h = mix(h, skill.getLevel());
			h = mix(h, skill.getCooldownEnd());
		}
		var equips = p.getEquips();
		h = mix(h, equips.size());
		for (int i = 0, n = equips.size(); i < n; i++) {
			var equip = equips.get(i);
			h = mix(h, equip.getSlot());
			h = mix(h, equip.getItemId());
			h = mix(h, equip.getTemplateId());
			h = mix(h, equip.getEnhanceLevel());
		}
		return h;
	}

	public static long checksumPlayerData(BPlayerData.Data p) {
		long h = 17L;
		h = mix(h, p.getRoleId());
		h = mix(h, p.getName().hashCode());
		var items = p.getItems();
		h = mix(h, items.size());
		for (int i = 0, n = items.size(); i < n; i++) {
			var item = items.get(i);
			h = mix(h, item.getId());
			h = mix(h, item.getTemplateId());
			h = mix(h, item.getCount());
			var attrs = item.getAttributes();
			h = mix(h, attrs.size());
			for (int j = 0, m = attrs.size(); j < m; j++) {
				var attr = attrs.get(j);
				h = mix(h, attr.getType());
				h = mix(h, attr.getValue());
			}
		}
		var skills = p.getSkills();
		h = mix(h, skills.size());
		for (int i = 0, n = skills.size(); i < n; i++) {
			var skill = skills.get(i);
			h = mix(h, skill.getId());
			h = mix(h, skill.getLevel());
			h = mix(h, skill.getCooldownEnd());
		}
		var equips = p.getEquips();
		h = mix(h, equips.size());
		for (int i = 0, n = equips.size(); i < n; i++) {
			var equip = equips.get(i);
			h = mix(h, equip.getSlot());
			h = mix(h, equip.getItemId());
			h = mix(h, equip.getTemplateId());
			h = mix(h, equip.getEnhanceLevel());
		}
		return h;
	}

	public static long checksumPlayerData(codecbench.proto.PlayerData p) {
		long h = 17L;
		h = mix(h, p.getRoleId());
		h = mix(h, p.getName().hashCode());
		int itemCount = p.getItemsCount();
		h = mix(h, itemCount);
		for (int i = 0; i < itemCount; i++) {
			var item = p.getItems(i);
			h = mix(h, item.getId());
			h = mix(h, item.getTemplateId());
			h = mix(h, item.getCount());
			int attrCount = item.getAttributesCount();
			h = mix(h, attrCount);
			for (int j = 0; j < attrCount; j++) {
				var attr = item.getAttributes(j);
				h = mix(h, attr.getType());
				h = mix(h, attr.getValue());
			}
		}
		int skillCount = p.getSkillsCount();
		h = mix(h, skillCount);
		for (int i = 0; i < skillCount; i++) {
			var skill = p.getSkills(i);
			h = mix(h, skill.getId());
			h = mix(h, skill.getLevel());
			h = mix(h, skill.getCooldownEnd());
		}
		int equipCount = p.getEquipsCount();
		h = mix(h, equipCount);
		for (int i = 0; i < equipCount; i++) {
			var equip = p.getEquips(i);
			h = mix(h, equip.getSlot());
			h = mix(h, equip.getItemId());
			h = mix(h, equip.getTemplateId());
			h = mix(h, equip.getEnhanceLevel());
		}
		return h;
	}

	public static long checksumPlayerData(codecbench.fb.PlayerData p) {
		long h = 17L;
		h = mix(h, p.roleId());
		String name = p.name();
		h = mix(h, (name != null ? name : "").hashCode());
		var itemObj = new codecbench.fb.Item();
		var attrObj = new codecbench.fb.Attribute();
		int itemCount = p.itemsLength();
		h = mix(h, itemCount);
		for (int i = 0; i < itemCount; i++) {
			p.items(itemObj, i);
			h = mix(h, itemObj.id());
			h = mix(h, itemObj.templateId());
			h = mix(h, itemObj.count());
			int attrCount = itemObj.attributesLength();
			h = mix(h, attrCount);
			for (int j = 0; j < attrCount; j++) {
				itemObj.attributes(attrObj, j);
				h = mix(h, attrObj.type());
				h = mix(h, attrObj.value());
			}
		}
		var skillObj = new codecbench.fb.Skill();
		int skillCount = p.skillsLength();
		h = mix(h, skillCount);
		for (int i = 0; i < skillCount; i++) {
			p.skills(skillObj, i);
			h = mix(h, skillObj.id());
			h = mix(h, skillObj.level());
			h = mix(h, skillObj.cooldownEnd());
		}
		var equipObj = new codecbench.fb.Equipment();
		int equipCount = p.equipsLength();
		h = mix(h, equipCount);
		for (int i = 0; i < equipCount; i++) {
			p.equips(equipObj, i);
			h = mix(h, equipObj.slot());
			h = mix(h, equipObj.itemId());
			h = mix(h, equipObj.templateId());
			h = mix(h, equipObj.enhanceLevel());
		}
		return h;
	}
}

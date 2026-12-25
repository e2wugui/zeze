package GameSim;

import Zeze.Net.Protocol;
import Zeze.Net.Rpc;
import demo.Game.BBattlePush;
import demo.Game.BChangePush;
import demo.Game.BClientReq;
import demo.Game.BClientRes;

/**
 * Real Zeze.Net Protocol/Rpc definitions for L2_MmoGameSim loopback traffic.
 * Uses an isolated moduleId (0x7f40) so it does not collide with demo.TestServer registrations.
 */
public final class GameProtocol {
	public static final int ModuleId = 0x7f40;

	public static final int PidGameRpc = 1;
	public static final int PidChangePush = 2;
	public static final int PidBattlePush = 3;

	public static final long TypeIdGameRpc = Protocol.makeTypeId(ModuleId, PidGameRpc);
	public static final long TypeIdChangePush = Protocol.makeTypeId(ModuleId, PidChangePush);
	public static final long TypeIdBattlePush = Protocol.makeTypeId(ModuleId, PidBattlePush);

	private GameProtocol() {
	}

	public static final class GameRpc extends Rpc<BClientReq, BClientRes> {
		public GameRpc() {
			Argument = new BClientReq();
			Result = new BClientRes();
		}

		@Override
		public int getModuleId() {
			return ModuleId;
		}

		@Override
		public int getProtocolId() {
			return PidGameRpc;
		}
	}

	public static final class ChangePush extends Protocol<BChangePush> {
		public ChangePush() {
			Argument = new BChangePush();
		}

		@Override
		public int getModuleId() {
			return ModuleId;
		}

		@Override
		public int getProtocolId() {
			return PidChangePush;
		}
	}

	public static final class BattlePush extends Protocol<BBattlePush> {
		public BattlePush() {
			Argument = new BBattlePush();
		}

		@Override
		public int getModuleId() {
			return ModuleId;
		}

		@Override
		public int getProtocolId() {
			return PidBattlePush;
		}
	}
}

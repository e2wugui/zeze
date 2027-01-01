package Game.Map;

import Zeze.Arch.ProviderUserSession;
import Zeze.Transaction.*;

public final class ModuleMap extends AbstractModule {
	@Override
	protected long ProcessCEnterWorld(CEnterWorld protocol) throws Exception {
		var session = ProviderUserSession.get(protocol);
		if (session.getRoleId() == null) {
			return Procedure.LogicError;
		}

		// map
		return Procedure.NotImplement;
	}

	@Override
	protected long ProcessCEnterWorldDone(CEnterWorldDone protocol) throws Exception {
		// map
		return Procedure.NotImplement;
	}

	// ZEZE_FILE_CHUNK {{{ GEN MODULE @formatter:off
    public ModuleMap(Game.App app) {
        super(app);
    }
	// ZEZE_FILE_CHUNK }}} GEN MODULE @formatter:on
}

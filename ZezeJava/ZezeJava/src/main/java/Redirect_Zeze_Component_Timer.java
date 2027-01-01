// auto-generated @formatter:off

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public class Redirect_Zeze_Component_Timer extends Zeze.Component.Timer implements Zeze.Arch.Gen.GenModule.RedirectModule {
    private volatile Zeze.Arch.@Nullable RedirectBase _redirect_;

    private Zeze.Arch.RedirectBase requireRedirect() {
        var redirect = _redirect_;
        if (redirect == null)
            throw new IllegalStateException("Redirect is not bound: " + getClass().getName());
        return redirect;
    }

    @Override
    protected void redirectCancel(int serverId, String timerId) {
        var _redirect_ = requireRedirect();
        var _t_ = _redirect_.choiceServer(this, serverId, false);
        if (_t_ == null) { // local: loop-back
            _redirect_.runVoid(Zeze.Transaction.TransactionLevel.None,
                () -> super.redirectCancel(serverId, timerId), "RedirectLoopBack_redirectCancel");
            return;
        }

        var _p_ = new Zeze.Builtin.ProviderDirect.ModuleRedirect();
        var _a_ = _p_.Argument;
        _a_.setModuleId(11016);
        _a_.setRedirectType(Zeze.Builtin.ProviderDirect.ModuleRedirect.RedirectTypeToServer);
        _a_.setHashCode(serverId);
        _a_.setKey(Long.hashCode(_t_.getSessionId()));
        _a_.setMethodFullName("Zeze.Component.Timer:redirectCancel");
        _a_.setServiceNamePrefix(_redirect_.providerApp.serverServiceNamePrefix);
        var _b_ = Zeze.Serialize.ByteBuffer.Allocate();
        var _m_ = 0L;
        _b_.WriteULong(_m_);
        _b_.WriteString(timerId);
        _a_.setParams(new Zeze.Net.Binary(_b_));

        _redirect_.sendVoid(_t_, _p_, "Zeze.Component.Timer:redirectCancel");
    }

    @SuppressWarnings({"unchecked", "RedundantSuppression"})
    public Redirect_Zeze_Component_Timer(Zeze.Application _app_) {
        super(_app_);
    }

    @Override
    @SuppressWarnings({"unchecked", "RedundantSuppression"})
    public void bindRedirect(Zeze.Arch.RedirectBase redirect) {
        if (_redirect_ != null)
            throw new IllegalStateException("Redirect already bound: " + getClass().getName());
        _redirect_ = redirect;

        redirect.handles.put("Zeze.Component.Timer:redirectCancel", new Zeze.Arch.RedirectHandle(
            Zeze.Transaction.TransactionLevel.None, (_hash_, _params_) -> {
                String timerId;
                var _b_ = _params_.Wrap();
                var _m_ = _b_.ReadULong();
                if ((_m_ & 0x1L) == 0) {
                    timerId = _b_.ReadString();
                } else
                    throw new IllegalArgumentException("null redirect parameter: timerId");
                super.redirectCancel(_hash_, timerId);
                return null;
            }, null, 0));
    }
}

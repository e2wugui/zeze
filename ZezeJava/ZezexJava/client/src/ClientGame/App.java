package ClientGame;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import Zeze.Builtin.LoginQueue.BLoginToken;
import Zeze.Config;
import Zeze.Net.Connector;
import Zeze.Services.LoginQueueClient;
import Zeze.Util.OutObject;
import Zeze.Util.TaskCompletionSource;

public final class App extends AbstractApp {
    private static final Singleton<App> singleton = new Singleton<>();

    public static App getInstance() {
        return singleton.get();
    }

    public static App startInstance(Transport transport) throws Exception {
        return singleton.startFresh(() -> create(transport), App::start);
    }

    public static void stopInstance() throws Exception {
        singleton.stop();
    }

    public volatile @Nullable Connector Connector;
    private final LoginQueueClient loginQueueClient = new LoginQueueClient();
    public final TaskCompletionSource<BLoginToken.Data> onLinkConnectedFuture = new TaskCompletionSource<>();
    private final int loginQueuePort;

    public enum Transport { TCP, WEBSOCKET }

    private final Transport transport;

    public static App create(Transport transport) throws Exception {
        return create(5020, transport);
    }

    public static App create(int loginQueuePort, Transport transport) throws Exception {
        return create(Config.load("client.xml"), loginQueuePort, transport);
    }

    public static App create(Config config, int loginQueuePort, Transport transport) throws Exception {
        // 客户端纯RPC零表：不建库。client.xml的默认Memory空桶无谓；MySQL重定向下250客户端
        // 各起一物理池瞬时需求>151连接上限（BenchRoleTimer风暴根源，2026-10-24终案）。
        config.setNoDatabase(true);
        var app = new App(config, loginQueuePort, transport);
        app.initializeModules();
        return app;
    }

    private App(Config config, int loginQueuePort, Transport transport) throws Exception {
        super(config);
        this.loginQueuePort = loginQueuePort;
        this.transport = java.util.Objects.requireNonNull(transport);
        onStop(() -> onLinkConnectedFuture.cancel(false));
    }

    @Override
    protected void onStart() throws Exception {
        startModules();
        startService();
        loginQueueClient.setQueueFull(() ->
                onLinkConnectedFuture.setException(new IllegalStateException("Login queue full")));
        loginQueueClient.setLoginToken(token -> connect(transport, token));
        onStop(loginQueueClient::stop);
        loginQueueClient.connect("127.0.0.1", loginQueuePort);
    }

    private void connect(Transport transport, BLoginToken.Data token) throws Exception {
        try {
            Connector connection;
            lock();
            try {
                if (!isRunning() || onLinkConnectedFuture.isDone() || Connector != null)
                    return;
                if (transport == Transport.WEBSOCKET) {
                    int port = token.getWebSocketPort();
                    if (port == 0) // 兼容未上报实际端口的旧版 Linkd
                        port = token.getLinkPort() + 10000;
                    if (port < 1 || port > 65535)
                        throw new IllegalArgumentException("Invalid WebSocket port: " + port);
                    var url = "ws://" + token.getLinkIp() + ":" + port + "/websocket";
                    connection = new Connector(true, url);
                    ClientService.addConnector(connection);
                } else {
                    var result = new OutObject<Connector>();
                    ClientService.tryGetOrAddConnector(token.getLinkIp(), token.getLinkPort(), true, result);
                    connection = Objects.requireNonNull(result.value);
                }
                Connector = connection;
                connection.start();
            } finally {
                unlock();
            }
            // 不持有应用锁等待握手，允许 stop 关闭连接并唤醒等待方。
            connection.WaitReady();
            lock();
            try {
                if (isRunning())
                    onLinkConnectedFuture.setResult(token);
            } finally {
                unlock();
            }
        } catch (Throwable failure) {
            lock();
            try {
                if (isRunning())
                    onLinkConnectedFuture.setException(failure);
            } finally {
                unlock();
            }
            throw failure;
        }
    }
}

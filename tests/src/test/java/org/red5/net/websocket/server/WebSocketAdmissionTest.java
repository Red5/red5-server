package org.red5.net.websocket.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.red5.net.websocket.WSConstants;
import org.red5.net.websocket.WebSocketConnection;
import org.red5.net.websocket.WebSocketPlugin;
import org.red5.net.websocket.WebSocketScope;
import org.red5.net.websocket.WebSocketScopeManager;
import org.red5.net.websocket.listener.DefaultWebSocketDataListener;
import org.red5.net.websocket.listener.WebSocketDataListener;
import org.red5.net.websocket.model.WSMessage;
import org.red5.server.Server;
import org.red5.server.adapter.MultiThreadedApplicationAdapter;
import org.red5.server.api.IServer;
import org.red5.server.api.scope.IBasicScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.api.scope.ScopeType;
import org.red5.server.plugin.PluginRegistry;
import org.red5.server.scope.Scope;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.web.context.WebApplicationContext;

import jakarta.servlet.http.HttpServlet;

/**
 * Verifies over real connections that an application decides about a WebSocket connection before any room is created for it, that refused
 * and failed connections leave nothing behind, and that the connection and room limits hold (issue #466).
 */
public class WebSocketAdmissionTest {

    private static final String APP = "wsadmission466";

    /** Application that records what it sees and decides by the given rule. */
    private static class DecidingApp extends MultiThreadedApplicationAdapter {

        final List<WebSocketConnection> asked = new CopyOnWriteArrayList<>(), disconnected = new CopyOnWriteArrayList<>();

        final List<String> pathsAsked = new CopyOnWriteArrayList<>(), scopesAsked = new CopyOnWriteArrayList<>();

        volatile Predicate<WebSocketConnection> rule = conn -> true;

        @Override
        public boolean appConnect(WebSocketConnection conn, Object[] params) {
            asked.add(conn);
            pathsAsked.add(conn.getPath());
            scopesAsked.add(conn.getScope().getScope().getName());
            return rule.test(conn);
        }

        @Override
        public boolean appDisconnect(WebSocketConnection conn) {
            disconnected.add(conn);
            return true;
        }

    }

    /** An application scope with a server, as a deployed one has; rooms cannot be created without it. */
    private static class ServerBackedApp extends Scope {

        private final Server server = new Server() {

            @Override
            public void notifyBasicScopeAdded(IBasicScope scope) {
            }

            @Override
            public void notifyBasicScopeRemoved(IBasicScope scope) {
            }

            @Override
            public void notifyScopeCreated(IScope scope) {
            }

            @Override
            public void notifyScopeRemoved(IScope scope) {
            }

        };

        ServerBackedApp(IScope global) {
            super(global, ScopeType.APPLICATION, APP, false);
        }

        @Override
        public IServer getServer() {
            return server;
        }

        @Override
        public String getContextPath() {
            return "/" + APP;
        }

    }

    /** Client side of a connection. */
    private static class Client implements WebSocket.Listener {

        final CompletableFuture<Integer> closed = new CompletableFuture<>();

        WebSocket socket;

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.completeExceptionally(error);
        }

        int closeCode() throws Exception {
            return closed.get(10, TimeUnit.SECONDS);
        }

    }

    private final HttpClient http = HttpClient.newHttpClient();

    private long pingInterval;

    private WebSocketPlugin plugin;

    private Scope appScope;

    private DecidingApp app;

    private WebSocketScopeManager manager;

    private Tomcat tomcat;

    private Context context;

    private Path baseDir;

    private DefaultServerEndpointConfigurator configurator;

    @Before
    public void setUp() throws Exception {
        pingInterval = WebSocketScopeManager.websocketPingInterval;
        WebSocketScopeManager.websocketPingInterval = -1;
        plugin = new WebSocketPlugin();
        PluginRegistry.register(plugin);
        appScope = new ServerBackedApp(new Scope(null, ScopeType.GLOBAL, "admissionhost", false));
        app = new DecidingApp();
        app.setScope(appScope);
        appScope.setHandler(app);
        plugin.setApplication(app);
        new WebSocketScope(appScope).register();
        manager = plugin.getManager(appScope);
        // a deployed application has at least one listener, without any its websocket scope goes away with the last connection
        manager.getScope("/" + APP).addListener(new DefaultWebSocketDataListener());
        baseDir = Files.createTempDirectory("wsadmission");
        tomcat = new Tomcat();
        tomcat.setBaseDir(baseDir.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        context = tomcat.addContext("/" + APP, baseDir.toString());
        StaticApplicationContext appCtx = new StaticApplicationContext();
        appCtx.getBeanFactory().registerSingleton("web.scope", appScope);
        appCtx.refresh();
        context.getServletContext().setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, appCtx);
        FilterDef def = new FilterDef();
        def.setFilterName("ws");
        def.setFilterClass(WsFilter.class.getName());
        def.setAsyncSupported("true");
        context.addFilterDef(def);
        FilterMap map = new FilterMap();
        map.setFilterName("ws");
        map.addURLPattern("/*");
        context.addFilterMap(map);
        // requests only reach the filter when some servlet is mapped
        Tomcat.addServlet(context, "none", new HttpServlet() {
        });
        context.addServletMappingDecoded("/", "none");
        context.addServletContainerInitializer((classes, ctx) -> WebSocketPlugin.getWsServerContainerInstance(ctx), null);
        tomcat.start();
        configurator = (DefaultServerEndpointConfigurator) WebSocketPlugin.getWsServerContainer(context.getServletContext()).findMapping("/" + APP).getConfig().getConfigurator();
    }

    @After
    public void tearDown() throws Exception {
        tomcat.stop();
        tomcat.destroy();
        plugin.removeManager(appScope);
        PluginRegistry.unregister(plugin);
        WebSocketScopeManager.websocketPingInterval = pingInterval;
        http.shutdownNow();
        try (var files = Files.walk(baseDir)) {
            files.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
        }
    }

    @Test
    public void testRefusedConnectionCreatesNoRooms() throws Exception {
        app.rule = conn -> false;
        assertEquals(1008, connect("/room1/inner").closeCode());
        assertEquals("the application sees the requested path", List.of("/" + APP + "/room1/inner"), app.pathsAsked);
        assertEquals("and the deepest scope that exists", List.of(APP), app.scopesAsked);
        assertFalse(appScope.hasChildScope("room1"));
        assertEquals(null, manager.getScope("/" + APP + "/room1/inner"));
        assertTrue("a connection that was never admitted is not disconnected", app.disconnected.isEmpty());
        // the stand-in scope must not replace the application's own
        assertSame(manager.getScope("/" + APP), appScope.getAttribute(WSConstants.WS_SCOPE));
    }

    @Test
    public void testThrowingApplicationRefusesConnection() throws Exception {
        app.rule = conn -> {
            throw new IllegalStateException("no decision");
        };
        assertEquals(1008, connect("/room1").closeCode());
        assertFalse(appScope.hasChildScope("room1"));
    }

    @Test
    public void testAdmittedConnectionJoinsNewRoom() throws Exception {
        Client client = connect("/room1/inner");
        WebSocketScope wsScope = awaitConnections("/room1/inner", 1);
        IScope room = wsScope.getScope();
        assertEquals("inner", room.getName());
        assertEquals("room1", room.getParent().getName());
        WebSocketConnection conn = app.asked.get(0);
        assertSame("the connection moves to the room's scope", wsScope, conn.getScope());
        assertEquals("/" + APP + "/room1/inner", conn.getPath());
        assertSame(wsScope, conn.getWsSession().getUserProperties().get(WSConstants.WS_SCOPE));
        assertFalse("the room has the application's listeners", wsScope.getListeners().isEmpty());
        // another connection shares the room
        Client second = connect("/room1/inner");
        assertSame(wsScope, awaitConnections("/room1/inner", 2));
        client.socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        await(() -> app.disconnected.size() == 1);
        assertSame(conn, app.disconnected.get(0));
        awaitConnections("/room1/inner", 1);
        second.socket.abort();
    }

    @Test
    public void testListenerAddedWhileDecidingReachesRoom() throws Exception {
        WebSocketDataListener listener = new WebSocketDataListener() {

            @Override
            public void onWSMessage(WSMessage message) {
            }

            @Override
            public void onWSConnect(WebSocketConnection conn) {
            }

            @Override
            public void onWSDisconnect(WebSocketConnection conn) {
            }

            @Override
            public void stop() {
            }

        };
        app.rule = conn -> {
            conn.getScope().addListener(listener);
            return true;
        };
        Client client = connect("/room1");
        assertTrue(awaitConnections("/room1", 1).getListeners().contains(listener));
        assertFalse(manager.getScope("/" + APP).getListeners().contains(listener));
        client.socket.abort();
    }

    @Test
    public void testFailedOpenRemovesCreatedRooms() throws Exception {
        manager.getScope("/" + APP).addListener(new WebSocketDataListener() {

            @Override
            public void onWSMessage(WSMessage message) {
            }

            @Override
            public void onWSConnect(WebSocketConnection conn) {
                throw new IllegalStateException("listener failed");
            }

            @Override
            public void onWSDisconnect(WebSocketConnection conn) {
            }

            @Override
            public void stop() {
            }

        });
        assertTrue(appScope.createChildScope("existing"));
        assertEquals(1011, connect("/existing/new/inner").closeCode());
        await(() -> !appScope.getScope("existing").hasChildScope("new"));
        assertTrue("a room that was there before stays", appScope.hasChildScope("existing"));
        assertEquals(null, manager.getScope("/" + APP + "/existing/new/inner"));
        assertEquals("an admitted connection is disconnected once", 1, app.disconnected.size());
        // the failed connection does not keep its place
        assertTrue(manager.beginOpen("/" + APP, 1));
        manager.endOpen("/" + APP);
    }

    @Test
    public void testInvalidRoomPathIsClosedCleanly() throws Exception {
        assertEquals(1003, connect("/bad%20name").closeCode());
        assertTrue(app.asked.isEmpty());
        assertTrue(appScope.getBasicScopeNames(ScopeType.ROOM).isEmpty());
    }

    @Test
    public void testRefusedClientThatNeverAnswersIsDisconnected() throws Exception {
        long timeout = WsHttpUpgradeHandler.refusedCloseTimeout;
        WsHttpUpgradeHandler.refusedCloseTimeout = 500;
        app.rule = conn -> false;
        // refused by the application, and before it is asked
        for (String path : List.of("/room1", "/bad%20name")) {
            try (Socket socket = new Socket("127.0.0.1", tomcat.getConnector().getLocalPort())) {
                socket.setSoTimeout(10_000);
                String request = "GET /" + APP + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
                socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                // ends when the server closes the socket, and times out if it does not
                byte[] received = socket.getInputStream().readAllBytes();
                assertTrue(new String(received, StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 101"));
            }
        }
        WsHttpUpgradeHandler.refusedCloseTimeout = timeout;
    }

    @Test
    public void testConnectionLimit() throws Exception {
        configurator.setMaxConnections(2);
        Client first = connect("/");
        Client second = connect("/room1");
        awaitConnections("/", 1);
        awaitConnections("/room1", 1);
        assertEquals(1013, connect("/").closeCode());
        assertEquals("the application is not asked about a connection over the limit", 2, app.asked.size());
        first.socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        awaitConnections("/", 0);
        Client third = connect("/");
        awaitConnections("/", 1);
        second.socket.abort();
        third.socket.abort();
    }

    @Test
    public void testRoomLimit() throws Exception {
        configurator.setMaxRooms(2);
        Client first = connect("/room1/inner");
        awaitConnections("/room1/inner", 1);
        assertEquals(1013, connect("/room2").closeCode());
        assertFalse(appScope.hasChildScope("room2"));
        assertEquals("the admitted connection is disconnected", 1, app.disconnected.size());
        // existing rooms and the application itself still accept connections
        Client second = connect("/room1");
        awaitConnections("/room1", 1);
        Client third = connect("/");
        awaitConnections("/", 1);
        for (Client client : List.of(first, second, third)) {
            client.socket.abort();
        }
    }

    @Test
    public void testEmptyRoomIsRemovedOnlyWhenUnused() throws Exception {
        Client client = connect("/room1");
        awaitConnections("/room1", 1);
        IScope room = appScope.getScope("room1");
        assertFalse("a room with a websocket connection is in use", manager.removeEmptyRoom(room, 0));
        client.socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        awaitConnections("/room1", 0);
        assertTrue(manager.beginOpen("/" + APP + "/room1", 0));
        assertFalse("a room with a connection opening on it is in use", manager.removeEmptyRoom(room, 0));
        manager.endOpen("/" + APP + "/room1");
        assertFalse("a room that was just used is kept", manager.removeEmptyRoom(room, 30_000));
        assertTrue(manager.removeEmptyRoom(room, 0));
        assertFalse(appScope.hasChildScope("room1"));
        assertNotNull("a new connection creates it again", connect("/room1"));
        awaitConnections("/room1", 1);
    }

    private Client connect(String path) {
        Client client = new Client();
        client.socket = http.newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/" + APP + path), client).join();
        return client;
    }

    private WebSocketScope awaitConnections(String path, int count) throws Exception {
        await(() -> {
            WebSocketScope wsScope = manager.getScope("/" + APP + path);
            return wsScope != null && wsScope.getConns().size() == count;
        });
        return manager.getScope("/" + APP + path);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 500 && !condition.getAsBoolean(); i++) {
            Thread.sleep(20);
        }
        assertTrue("condition not met in time", condition.getAsBoolean());
    }

}

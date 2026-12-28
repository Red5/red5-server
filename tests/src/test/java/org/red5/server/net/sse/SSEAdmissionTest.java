package org.red5.server.net.sse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Test;
import org.red5.server.adapter.MultiThreadedApplicationAdapter;
import org.red5.server.api.IServer;
import org.red5.server.api.scope.IGlobalScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.api.scope.ScopeType;
import org.red5.server.api.sse.ISSEAuthorizationHandler;
import org.red5.server.scope.Scope;
import org.red5.server.scope.WebScope;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.StaticWebApplicationContext;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Verifies who may subscribe to and publish on the SSE endpoint, its connection limits, and when connections are closed (issue #468).
 */
public class SSEAdmissionTest {

    private static final String APP = "sseapp";

    /** Handler of an application that decides about SSE requests and records them. */
    private static class DecidingApp extends MultiThreadedApplicationAdapter implements ISSEAuthorizationHandler {

        final List<String> publishes = new ArrayList<>();

        volatile boolean answer = true, fail;

        @Override
        public boolean sseSubscribe(HttpServletRequest request, IScope scope) {
            if (fail) {
                throw new IllegalStateException("no decision");
            }
            return answer;
        }

        @Override
        public boolean ssePublish(HttpServletRequest request, IScope scope, String connectionId, String event) {
            publishes.add(scope.getName() + "|" + connectionId + "|" + event);
            return answer;
        }

    }

    /** Request with its response, as seen by the client. */
    private static class Exchange {

        int status;

        final ByteArrayOutputStream body = new ByteArrayOutputStream();

    }

    private final SSEManager manager = new SSEManager();

    private Scope appScope;

    /** Path of the web application the servlet runs in. */
    private String contextPath = "/" + APP;

    @Before
    public void setUp() {
        appScope = new Scope(null, ScopeType.APPLICATION, APP, false);
        // accepts everyone, for the tests that are not about authorization
        appScope.setHandler(new DecidingApp());
    }

    @Test
    public void testRequestsWithoutHandlerAreRefusedByDefault() throws Exception {
        appScope.setHandler(new MultiThreadedApplicationAdapter());
        // a value other than false does not open the endpoint
        for (Map<String, String> params : List.of(Map.of("allowPost", "true"), Map.of("allowPost", "true", "requireAuthorization", "no"))) {
            SSEServlet servlet = servlet(params);
            assertEquals(403, subscribe(servlet, "10.0.0.1", null).status);
            assertEquals(403, post(servlet, "{\"event\":\"e\",\"data\":\"d\"}").status);
        }
        assertEquals(0, manager.getConnectionCount());
    }

    @Test
    public void testHandlerIsAskedWhenAuthorizationIsNotRequired() throws Exception {
        DecidingApp app = new DecidingApp();
        app.answer = false;
        appScope.setHandler(app);
        assertEquals(403, subscribe(servlet(Map.of("requireAuthorization", "false")), "10.0.0.1", null).status);
    }

    @Test
    public void testRequestPathDoesNotSelectTheApplication() throws Exception {
        subscribe(servlet(Map.of()), "10.0.0.1", null);
        assertEquals(appScope, manager.getAllConnections().iterator().next().getScope());
    }

    @Test
    public void testMissingApplicationIsRefused() throws Exception {
        contextPath = "/missing";
        assertEquals(500, subscribe(servlet(Map.of("requireAuthorization", "false")), "10.0.0.1", null).status);
        assertEquals(0, manager.getConnectionCount());
    }

    @Test
    public void testPublicFeedAcceptsWithoutHandler() throws Exception {
        appScope.setHandler(new MultiThreadedApplicationAdapter());
        Exchange exchange = subscribe(servlet(Map.of("requireAuthorization", " False ")), "10.0.0.1", null);
        assertEquals(0, exchange.status);
        assertEquals(1, manager.getConnectionCount());
        assertTrue(exchange.body.toString(StandardCharsets.UTF_8).contains("event: connection\n"));
    }

    @Test
    public void testRequiredAuthorizationRefusesWithoutHandler() throws Exception {
        appScope.setHandler(new MultiThreadedApplicationAdapter());
        SSEServlet servlet = servlet(Map.of("requireAuthorization", "true", "allowPost", "true"));
        assertEquals(403, subscribe(servlet, "10.0.0.1", null).status);
        assertEquals(403, post(servlet, "{\"event\":\"e\",\"data\":\"d\"}").status);
        assertEquals(0, manager.getConnectionCount());
    }

    @Test
    public void testHandlerDecidesAboutSubscribers() throws Exception {
        DecidingApp app = new DecidingApp();
        appScope.setHandler(app);
        SSEServlet servlet = servlet(Map.of("requireAuthorization", "true"));
        assertEquals(0, subscribe(servlet, "10.0.0.1", null).status);
        app.answer = false;
        assertEquals(403, subscribe(servlet, "10.0.0.1", null).status);
        app.answer = true;
        app.fail = true;
        assertEquals("an exception refuses", 403, subscribe(servlet, "10.0.0.1", null).status);
        assertEquals(1, manager.getConnectionCount());
    }

    @Test
    public void testHandlerDecidesAboutPublishers() throws Exception {
        DecidingApp app = new DecidingApp();
        appScope.setHandler(app);
        SSEServlet servlet = servlet(Map.of("allowPost", "true"));
        Exchange subscriber = subscribe(servlet, "10.0.0.1", null);
        String id = manager.getAllConnections().iterator().next().getConnectionId();
        assertEquals(200, post(servlet, "{\"event\":\"all\",\"data\":\"one\"}").status);
        assertEquals(200, post(servlet, "{\"event\":\"single\",\"data\":\"two\",\"connectionId\":\"" + id + "\"}").status);
        app.answer = false;
        assertEquals(403, post(servlet, "{\"event\":\"refused\",\"data\":\"three\"}").status);
        assertEquals(List.of(APP + "|null|all", APP + "|" + id + "|single", APP + "|null|refused"), app.publishes);
        String received = subscriber.body.toString(StandardCharsets.UTF_8);
        assertTrue(received.contains("data: one\n"));
        assertTrue(received.contains("data: two\n"));
        assertFalse(received.contains("three"));
    }

    @Test
    public void testPublishToAnotherApplicationIsRefused() throws Exception {
        DecidingApp app = new DecidingApp();
        appScope.setHandler(app);
        SSEServlet servlet = servlet(Map.of("allowPost", "true"));
        assertEquals(403, post(servlet, "{\"event\":\"e\",\"data\":\"d\",\"scope\":\"other\"}").status);
        assertTrue("the handler is not asked about scopes of another application", app.publishes.isEmpty());
        // nor is another application's connection reachable by its id
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        manager.addConnection(new SSEConnection("foreign", null, response(new Exchange(), body), new Scope(null, ScopeType.APPLICATION, "other", false)));
        post(servlet, "{\"event\":\"e\",\"data\":\"d\",\"connectionId\":\"foreign\"}");
        assertEquals(0, body.size());
    }

    @Test
    public void testLimits() throws Exception {
        SSEServlet perAddress = servlet(Map.of("maxConnectionsPerAddress", "1"));
        assertEquals(0, subscribe(perAddress, "10.0.0.1", null).status);
        assertEquals(503, subscribe(perAddress, "10.0.0.1", null).status);
        assertEquals(0, subscribe(perAddress, "10.0.0.2", null).status);
        SSEServlet perPrincipal = servlet(Map.of("maxConnectionsPerPrincipal", "1"));
        assertEquals(0, subscribe(perPrincipal, "10.0.0.3", "alice").status);
        assertEquals(503, subscribe(perPrincipal, "10.0.0.4", "alice").status);
        assertEquals(0, subscribe(perPrincipal, "10.0.0.4", "bob").status);
        assertEquals("unauthenticated clients are not one user", 0, subscribe(perPrincipal, "10.0.0.4", null).status);
        assertEquals(5, manager.getConnectionCount());
        SSEServlet perApplication = servlet(Map.of("maxConnectionsPerApplication", "6"));
        assertEquals(0, subscribe(perApplication, "10.0.0.5", null).status);
        assertEquals(503, subscribe(perApplication, "10.0.0.6", null).status);
        // a closed connection makes space
        manager.closeConnection(manager.getAllConnections().iterator().next().getConnectionId());
        assertEquals(0, subscribe(perApplication, "10.0.0.6", null).status);
    }

    @Test
    public void testSimultaneousRequestsCannotPassALimit() throws Exception {
        SSEServlet servlet = servlet(Map.of("maxConnections", "5"));
        ExecutorService executor = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        for (int i = 0; i < 200; i++) {
            executor.submit(() -> {
                start.await();
                return subscribe(servlet, "10.0.0.1", null);
            });
        }
        start.countDown();
        executor.shutdown();
        assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS));
        assertEquals(5, manager.getConnectionCount());
    }

    @Test
    public void testKeepAlivesDoNotKeepAnIdleConnection() throws Exception {
        manager.setIdleTimeoutMs(300);
        SSEConnection idle = connection("idle"), used = connection("used");
        for (int i = 0; i < 5; i++) {
            Thread.sleep(100);
            assertTrue(idle.sendKeepAlive());
            assertTrue(used.sendEvent("e", "d"));
        }
        manager.cleanupStaleConnections();
        assertNull(manager.getConnection("idle"));
        assertFalse(idle.isConnected());
        assertSame(used, manager.getConnection("used"));
    }

    @Test
    public void testLifetimeClosesABusyConnection() throws Exception {
        manager.setMaxLifetimeMs(100);
        SSEConnection conn = connection("busy");
        Thread.sleep(200);
        assertTrue(conn.sendEvent("e", "d"));
        manager.cleanupStaleConnections();
        assertFalse(conn.isConnected());
    }

    @Test
    public void testIdleConnectionsStayOpenByDefault() throws Exception {
        manager.setConnectionTimeoutMs(300);
        SSEConnection conn = connection("quiet");
        for (int i = 0; i < 5; i++) {
            Thread.sleep(100);
            assertTrue(conn.sendKeepAlive());
        }
        manager.cleanupStaleConnections();
        assertTrue("keep-alives still count for the connection timeout", conn.isConnected());
    }

    private SSEConnection connection(String id) {
        SSEConnection conn = new SSEConnection(id, null, response(new Exchange(), new ByteArrayOutputStream()), appScope);
        manager.addConnection(conn);
        return conn;
    }

    private Exchange subscribe(SSEServlet servlet, String address, String user) throws Exception {
        Exchange exchange = new Exchange();
        servlet.doGet(request(address, user, null), response(exchange, exchange.body));
        return exchange;
    }

    private Exchange post(SSEServlet servlet, String json) throws Exception {
        Exchange exchange = new Exchange();
        servlet.doPost(request("10.0.0.9", null, json), response(exchange, exchange.body));
        return exchange;
    }

    private SSEServlet servlet(Map<String, String> params) throws Exception {
        Scope other = new Scope(null, ScopeType.APPLICATION, "other", false);
        IGlobalScope global = proxy(IGlobalScope.class, (name, args) -> {
            switch (name) {
                case "getName":
                    return "default";
                case "hasChildScope":
                    return List.of("other", APP).contains(args[0]);
                case "getScope":
                    return "other".equals(args[0]) ? other : APP.equals(args[0]) ? appScope : null;
                default:
                    return null;
            }
        });
        SSEService service = new SSEService();
        service.setSseManager(manager);
        StaticWebApplicationContext appCtx = new StaticWebApplicationContext();
        appCtx.getBeanFactory().registerSingleton("red5.server", proxy(IServer.class, (name, args) -> "getGlobal".equals(name) ? global : null));
        appCtx.getBeanFactory().registerSingleton("web.scope", new WebScope() {

            @Override
            public Object getServiceHandler(String name) {
                return service;
            }

        });
        ServletContext context = proxy(ServletContext.class, (name, args) -> {
            if ("getContextPath".equals(name)) {
                return contextPath;
            }
            return "getAttribute".equals(name) && WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE.equals(args[0]) ? appCtx : null;
        });
        ServletConfig config = proxy(ServletConfig.class, (name, args) -> {
            switch (name) {
                case "getInitParameter":
                    return params.get(args[0]);
                case "getInitParameterNames":
                    return Collections.enumeration(params.keySet());
                case "getServletContext":
                    return context;
                case "getServletName":
                    return "sse";
                default:
                    return null;
            }
        });
        SSEServlet servlet = new SSEServlet();
        servlet.init(config);
        return servlet;
    }

    private static HttpServletRequest request(String address, String user, String body) {
        Map<String, Object> attributes = new HashMap<>();
        byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        return proxy(HttpServletRequest.class, (name, args) -> {
            switch (name) {
                case "getHeader":
                    return "Accept".equals(args[0]) ? "text/event-stream" : null;
                case "getContentType":
                    return "application/json";
                case "getContentLengthLong":
                    return (long) bytes.length;
                case "getInputStream":
                    return input(bytes);
                case "getContextPath":
                    // the container returns this as the client wrote it
                    return "/other/../" + APP;
                case "getRequestURI":
                    return "/" + APP + "/events";
                case "getRemoteAddr":
                    return address;
                case "getUserPrincipal":
                    return user != null ? (Principal) () -> user : null;
                case "setAttribute":
                    return attributes.put((String) args[0], args[1]);
                case "getAttribute":
                    return attributes.get(args[0]);
                case "startAsync":
                    return proxy(AsyncContext.class, (n, a) -> null);
                default:
                    return null;
            }
        });
    }

    private static HttpServletResponse response(Exchange exchange, ByteArrayOutputStream body) {
        ServletOutputStream output = new ServletOutputStream() {

            @Override
            public void write(int b) {
                body.write(b);
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
            }

        };
        return proxy(HttpServletResponse.class, (name, args) -> {
            switch (name) {
                case "setStatus":
                case "sendError":
                    exchange.status = (Integer) args[0];
                    return null;
                case "getOutputStream":
                    return output;
                default:
                    return null;
            }
        });
    }

    private static ServletInputStream input(byte[] bytes) {
        ByteArrayInputStream in = new ByteArrayInputStream(bytes);
        return new ServletInputStream() {

            @Override
            public int read() {
                return in.read();
            }

            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
            }

        };
    }

    interface Handler {
        Object handle(String name, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Handler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (p, method, args) -> {
            Object result = handler.handle(method.getName(), args);
            if (result == null && method.getReturnType() == boolean.class) {
                return false;
            }
            if (result == null && method.getReturnType() == int.class) {
                return 0;
            }
            if (result == null && method.getReturnType() == long.class) {
                return 0L;
            }
            return result;
        });
    }

}

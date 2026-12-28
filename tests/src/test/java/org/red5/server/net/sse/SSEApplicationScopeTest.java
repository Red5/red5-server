package org.red5.server.net.sse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.function.BiFunction;

import org.junit.Test;
import org.red5.server.api.IServer;
import org.red5.server.api.scope.IGlobalScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.api.scope.ScopeType;
import org.red5.server.scope.Scope;
import org.red5.server.scope.WebScope;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.StaticWebApplicationContext;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The servlet serves the application of the web application it runs in, whatever path the client wrote.
 */
public class SSEApplicationScopeTest {

    private final Map<String, IScope> apps = Map.of("live", new Scope(null, ScopeType.APPLICATION, "live", false), "chat", new Scope(null, ScopeType.APPLICATION, "chat", false));

    private final SSEManager manager = new SSEManager();

    @Test
    public void testRequestPathDoesNotSelectTheApplication() throws Exception {
        subscribe("/chat", "/live/../chat");
        assertEquals(1, manager.getConnectionCount());
        assertSame(apps.get("chat"), manager.getAllConnections().iterator().next().getScope());
    }

    @Test
    public void testMissingApplicationIsRefused() throws Exception {
        assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, subscribe("/missing", "/missing"));
        assertEquals(0, manager.getConnectionCount());
    }

    private int subscribe(String contextPath, String requestedPath) throws Exception {
        IGlobalScope global = proxy(IGlobalScope.class, (name, args) -> switch (name) {
            case "getName" -> "default";
            case "hasChildScope" -> apps.containsKey(args[0]);
            case "getScope" -> apps.get(args[0]);
            default -> null;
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
        ServletContext context = proxy(ServletContext.class, (name, args) -> switch (name) {
            case "getContextPath" -> contextPath;
            case "getAttribute" -> WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE.equals(args[0]) ? appCtx : null;
            default -> null;
        });
        ServletConfig config = proxy(ServletConfig.class, (name, args) -> "getServletContext".equals(name) ? context : null);
        HttpServletRequest request = proxy(HttpServletRequest.class, (name, args) -> switch (name) {
            case "getHeader" -> "Accept".equals(args[0]) ? "text/event-stream" : null;
            // the container returns this as the client wrote it
            case "getContextPath" -> requestedPath;
            case "startAsync" -> proxy(AsyncContext.class, (n, a) -> null);
            default -> null;
        });
        ServletOutputStream output = new ServletOutputStream() {

            private final ByteArrayOutputStream body = new ByteArrayOutputStream();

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
        int[] status = new int[1];
        HttpServletResponse response = proxy(HttpServletResponse.class, (name, args) -> {
            if ("sendError".equals(name)) {
                status[0] = (Integer) args[0];
            }
            return "getOutputStream".equals(name) ? output : null;
        });
        SSEServlet servlet = new SSEServlet();
        servlet.init(config);
        servlet.doGet(request, response);
        return status[0];
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (p, method, args) -> {
            Object result = handler.apply(method.getName(), args);
            if (result == null && method.getReturnType() == boolean.class) {
                return false;
            }
            if (result == null && method.getReturnType() == int.class) {
                return 0;
            }
            return result;
        });
    }

}

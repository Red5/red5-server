package org.red5.server.net.mediabunny;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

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

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;

/**
 * The servlet serves the application of the web application it runs in, and no other.
 */
public class MediaBunnyApplicationScopeTest {

    private final Map<String, IScope> apps = Map.of("live", new Scope(null, ScopeType.APPLICATION, "live", false), "chat", new Scope(null, ScopeType.APPLICATION, "chat", false));

    @Test
    public void testScopeIsThatOfTheWebApplication() throws Exception {
        assertSame(apps.get("chat"), scope("/chat"));
        assertSame("the root web application uses live", apps.get("live"), scope(""));
        assertNull("no other application takes over", scope("/missing"));
    }

    private IScope scope(String contextPath) throws Exception {
        IGlobalScope global = proxy(IGlobalScope.class, (name, args) -> switch (name) {
            case "getName" -> "default";
            case "hasChildScope" -> apps.containsKey(args[0]);
            case "getScope" -> apps.get(args[0]);
            default -> null;
        });
        StaticWebApplicationContext appCtx = new StaticWebApplicationContext();
        appCtx.getBeanFactory().registerSingleton("red5.server", proxy(IServer.class, (name, args) -> "getGlobal".equals(name) ? global : null));
        appCtx.getBeanFactory().registerSingleton("web.scope", new WebScope());
        ServletContext context = proxy(ServletContext.class, (name, args) -> switch (name) {
            case "getContextPath" -> contextPath;
            case "getAttribute" -> WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE.equals(args[0]) ? appCtx : null;
            default -> null;
        });
        ServletConfig config = proxy(ServletConfig.class, (name, args) -> "getServletContext".equals(name) ? context : null);
        MediaBunnyServlet servlet = new MediaBunnyServlet();
        servlet.init(config);
        try {
            return servlet.getScope();
        } finally {
            servlet.destroy();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (p, method, args) -> {
            Object result = handler.apply(method.getName(), args);
            return result == null && method.getReturnType() == boolean.class ? Boolean.FALSE : result;
        });
    }

}

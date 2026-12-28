package org.red5.net.websocket.server;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Stream;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.websocket.Extension;
import jakarta.websocket.HandshakeResponse;
import jakarta.websocket.server.HandshakeRequest;
import jakarta.websocket.server.ServerEndpointConfig;

import org.red5.net.websocket.WSConstants;
import org.red5.net.websocket.WebSocketPlugin;
import org.red5.net.websocket.WebSocketScope;
import org.red5.net.websocket.WebSocketScopeManager;
import org.red5.net.websocket.listener.IWebSocketDataListener;
import org.red5.server.api.scope.IBasicScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.plugin.PluginRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Red5 implementation of the WebSocket JSR365 ServerEndpointConfig.Configurator. One instance serves one web application on one host and
 * is bound to that application's scope.
 * <p>
 * Origin checking starts from the {@link WebSocketPlugin} defaults and is set per web application with these web.xml context-params (or
 * servlet context attributes of the same names):
 *
 * <pre>
 * &lt;context-param&gt;
 *     &lt;param-name&gt;crossOriginPolicy&lt;/param-name&gt;
 *     &lt;param-value&gt;true&lt;/param-value&gt;
 * &lt;/context-param&gt;
 * &lt;context-param&gt;
 *     &lt;param-name&gt;allowedOrigins&lt;/param-name&gt;
 *     &lt;param-value&gt;https://example.com,https://example.com:8443&lt;/param-value&gt;
 * &lt;/context-param&gt;
 * </pre>
 *
 * <code>crossOriginPolicy</code> is true by default: {@link #checkOrigin(String, String)} accepts a handshake from the request's own
 * origin, see {@link #isSameOrigin(String, String)}, or from an entry of <code>allowedOrigins</code>, see
 * {@link #originMatches(String, String)}, and rejects any other with 403. <code>allowedOrigins</code> is empty by default, so only
 * same-origin handshakes are accepted; an entry without a scheme matches its host, and port if given, under any scheme, and
 * <code>*</code> accepts any origin. A handshake without an Origin header comes from a non-browser client and is accepted unless the
 * <code>allowMissingOrigin</code> context-param is false. Setting <code>crossOriginPolicy</code> to false accepts every origin. The HTTP
 * principal, session and cookies of the upgrade request are carried into the WebSocket connection, so with checking off any site the user
 * visits can open an authenticated connection.
 *
 * @author Paul Gregoire
 */
public class DefaultServerEndpointConfigurator extends ServerEndpointConfig.Configurator {

    /**
     * Maximum number of room levels below the application a websocket path may create, configurable with the
     * red5.websocket.max_room_depth system property.
     */
    public static final int MAX_ROOM_DEPTH = Integer.getInteger("red5.websocket.max_room_depth", 4);

    private static final Pattern ROOM_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final Logger log = LoggerFactory.getLogger(DefaultServerEndpointConfigurator.class);

    // application scope of the web application served by this endpoint configurator; handshakes only use this scope's manager
    private volatile IScope applicationScope;

    // Cross-origin policy enable/disabled (defaults to the plugin's setting)
    private boolean crossOriginPolicy = WebSocketPlugin.isCrossOriginPolicy();

    // Cross-origin names (defaults to the plugin's setting)
    private String[] allowedOrigins = WebSocketPlugin.getAllowedOrigins();

    // Whether a handshake without an Origin header is accepted while checking is on (defaults to the plugin's setting)
    private boolean allowMissingOrigin = WebSocketPlugin.isAllowMissingOrigin();

    // Most connections open at once in this web application, 0 for no limit
    private int maxConnections = Integer.getInteger("red5.websocket.max_connections", 0);

    // Most rooms in this web application beyond which handshakes create no more, 0 for no limit
    private int maxRooms = Integer.getInteger("red5.websocket.max_rooms", 0);

    // holds handshake modification implementations
    private CopyOnWriteArraySet<HandshakeModifier> handshakeModifiers = new CopyOnWriteArraySet<>();

    /** {@inheritDoc} */
    @Override
    public <T> T getEndpointInstance(Class<T> clazz) throws InstantiationException {
        log.debug("getEndpointInstance: {}", clazz.getName());
        try {
            return clazz.getConstructor().newInstance();
        } catch (InstantiationException e) {
            throw e;
        } catch (ReflectiveOperationException e) {
            InstantiationException ie = new InstantiationException();
            ie.initCause(e);
            throw ie;
        }
    }

    /** {@inheritDoc} */
    @Override
    public String getNegotiatedSubprotocol(List<String> supported, List<String> requested) {
        // clients may send a token as a subprotocol, so do not log what was requested
        log.debug("getNegotiatedSubprotocol - supported: {} requested: {}", supported, requested.size());
        if (supported.contains("*")) {
            // return the first one in the list
            return requested.isEmpty() ? "" : requested.get(0);
        } else {
            for (String request : requested) {
                if (supported.contains(request)) {
                    return request;
                }
            }
        }
        return "";
    }

    /** {@inheritDoc} */
    @Override
    public List<Extension> getNegotiatedExtensions(List<Extension> installed, List<Extension> requested) {
        log.debug("getNegotiatedExtensions - installed: {} requested: {}", installed, requested);
        Set<String> installedNames = new HashSet<>();
        for (Extension e : installed) {
            installedNames.add(e.getName());
        }
        List<Extension> result = new ArrayList<>();
        for (Extension request : requested) {
            if (installedNames.contains(request.getName())) {
                result.add(request);
            }
        }
        return result;
    }

    /**
     * {@inheritDoc}
     *
     * Without the request this cannot recognize a same-origin handshake, so only allowed origins are accepted; the upgrade uses
     * {@link #checkOrigin(String, String)} with the request's host.
     */
    @Override
    public boolean checkOrigin(String originHeaderValue) {
        return checkOrigin(originHeaderValue, null);
    }

    /**
     * Checks the Origin header of a handshake. With origin checking disabled every handshake is accepted. With it enabled, the default, a
     * handshake is accepted when its origin is the request's own, see {@link #isSameOrigin(String, String)}, or matches an allowed origin,
     * see {@link #originMatches(String, String)}; a handshake without an Origin header is accepted when allowMissingOrigin is true, the
     * default.
     *
     * @param originHeaderValue Origin header value, or null when the header is missing
     * @param requestHost host and optional port the request was made to, see {@link #requestHost(HttpServletRequest)}, or null if unknown
     * @return true if the handshake may proceed
     */
    public boolean checkOrigin(String originHeaderValue, String requestHost) {
        log.debug("checkOrigin: {} host: {}", originHeaderValue, requestHost);
        if (!crossOriginPolicy) {
            return true;
        }
        if (originHeaderValue == null) {
            // browsers always send an Origin, so this is a non-browser client
            if (!allowMissingOrigin) {
                log.info("Origin header is missing and missing origins are not allowed");
                return false;
            }
            return true;
        }
        if (requestHost != null && isSameOrigin(originHeaderValue, requestHost)) {
            return true;
        }
        log.debug("allowedOrigins: {}", Arrays.toString(allowedOrigins));
        // allow "*" == any / all, otherwise the origin must equal an allowed origin
        if (!Stream.of(allowedOrigins).anyMatch(allowed -> originMatches(allowed, originHeaderValue))) {
            log.info("Origin: {} is not the request's own ({}) and did not match the allowed: {}", originHeaderValue, requestHost, Arrays.toString(allowedOrigins));
            return false;
        }
        return true;
    }

    /**
     * Returns the host, and port if given, that a request was made to: the first X-Forwarded-Host value when a reverse proxy set one,
     * otherwise the Host header. A browser cannot set either header on a WebSocket handshake, so a cross-site page cannot use them to pass
     * as same-origin.
     *
     * @param request upgrade request
     * @return host[:port], or null when the request carries neither header
     */
    public static String requestHost(HttpServletRequest request) {
        String host = request.getHeader("X-Forwarded-Host");
        if (host != null && !host.isBlank()) {
            int comma = host.indexOf(',');
            return (comma == -1 ? host : host.substring(0, comma)).trim();
        }
        host = request.getHeader("Host");
        return (host == null || host.isBlank()) ? null : host.trim();
    }

    /**
     * Returns whether an Origin header names the site a request was made to: its host equals the request host, case ignored, and its
     * port equals the request host's port or, when the request host gives none, the default port of the Origin's scheme. The scheme is not
     * compared, since a TLS terminating proxy hides it, so a page served over http may connect to the same host and port over wss.
     *
     * @param origin Origin header value
     * @param requestHost host[:port] the request was made to
     * @return true if the origin is the request's own
     */
    public static boolean isSameOrigin(String origin, String requestHost) {
        if (origin == null || requestHost == null || requestHost.isBlank()) {
            return false;
        }
        String[] actual = parseOrigin(origin.trim());
        if (actual == null) {
            return false;
        }
        // under the origin's scheme, so a request host without a port gets that scheme's default port
        String[] expected = parseOrigin(actual[0] + "://" + requestHost.trim());
        return expected != null && expected[1].equals(actual[1]) && expected[2].equals(actual[2]);
    }

    /**
     * Compares an Origin header with an allowed origin. "*" allows any origin. An allowed origin with a scheme, such as
     * https://example.com:8443, must equal the header's scheme, host and port, with default ports filled in and case ignored. An
     * allowed origin without a scheme, such as example.com or example.com:8443, matches that exact host, and port if given, under any
     * scheme. Suffixes and sub-domains never match.
     *
     * @param allowed allowed origin
     * @param origin Origin header value
     * @return true if the origin is allowed
     */
    public static boolean originMatches(String allowed, String origin) {
        if (allowed == null) {
            return false;
        }
        allowed = allowed.trim();
        if ("*".equals(allowed)) {
            return true;
        }
        String[] actual = parseOrigin(origin.trim());
        if (actual == null) {
            return false;
        }
        if (allowed.contains("://")) {
            String[] expected = parseOrigin(allowed);
            return expected != null && Arrays.equals(expected, actual);
        }
        // host[:port] without a scheme
        String[] expected = parseOrigin("scheme://" + allowed);
        if (expected == null) {
            return false;
        }
        boolean portGiven = allowed.lastIndexOf(':') > allowed.lastIndexOf(']');
        return expected[1].equals(actual[1]) && (!portGiven || expected[2].equals(actual[2]));
    }

    /**
     * Parses a serialized origin into lower-case scheme, host and port, filling in the default port for http, https, ws and wss.
     *
     * @param origin origin such as https://example.com
     * @return scheme, host and port, or null when it is not a valid origin
     */
    private static String[] parseOrigin(String origin) {
        try {
            URI uri = new URI(origin);
            String scheme = uri.getScheme(), host = uri.getHost();
            if (scheme == null || host == null || uri.getRawUserInfo() != null || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())) || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return null;
            }
            scheme = scheme.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            if (port == -1) {
                switch (scheme) {
                    case "http":
                    case "ws":
                        port = 80;
                        break;
                    case "https":
                    case "wss":
                        port = 443;
                        break;
                    default:
                        break;
                }
            }
            return new String[] { scheme, host.toLowerCase(Locale.ROOT), String.valueOf(port) };
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** {@inheritDoc} */
    @Override
    public void modifyHandshake(ServerEndpointConfig sec, HandshakeRequest request, HandshakeResponse response) {
        //log.debug("modifyHandshake - config: {} req: {} resp: {}", sec, request, response);
        // get the path for this request
        String path = request.getRequestURI().toString();
        // trim websocket protocol etc from the path
        // look for ws:// or wss:// prefixed paths
        if (path.startsWith("wss")) {
            path = path.substring(6);
            // now skip to first slash
            path = path.substring(path.indexOf('/'));
        } else if (path.startsWith("ws")) {
            path = path.substring(5);
            // now skip to first slash
            path = path.substring(path.indexOf('/'));
        }
        // trim off any non-path endings (like ?id=xxx or fragments)
        int idx = path.indexOf('?');
        if (idx == -1) {
            idx = path.indexOf('#');
        }
        if (idx != -1) {
            path = path.substring(0, idx);
        }
        // normalize path by removing trailing slashes (e.g., "/live/" -> "/live")
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        log.debug("Normalized path: {}", path);
        // get the manager of the application scope bound to this endpoint, never one found by application name
        IScope appScope = applicationScope;
        WebSocketPlugin plugin = (WebSocketPlugin) PluginRegistry.getPlugin(WebSocketPlugin.NAME);
        WebSocketScopeManager manager = (appScope != null && plugin != null) ? plugin.getManager(appScope) : null;
        if (manager != null) {
            // add the websocket scope manager to the user props
            sec.getUserProperties().put(WSConstants.WS_MANAGER, manager);
            // get the associated scope
            WebSocketScope scope = manager.getScope(path);
            log.debug("WebSocketScope: {}", scope);
            if (scope == null && !isValidRoomPath(path)) {
                log.warn("Refusing to create websocket room scopes for invalid path: {}", path);
            } else if (scope == null) {
                // rooms are only created once the application admits the connection, see WsHttpUpgradeHandler.init
                IScope existing = findMissingRoomParent(appScope, path);
                scope = existing != null ? new PendingWebSocketScope(existing, path, applicationWebSocketScope(appScope)) : openScope(manager, appScope, path);
            }
            // add the websocket scope to the user props if available
            if (scope != null) {
                sec.getUserProperties().put(WSConstants.WS_SCOPE, scope);
                // run through any modifiers
                handshakeModifiers.forEach(modifier -> {
                    modifier.modifyHandshake(request, response);
                });
            } else {
                log.warn("WebSocket scope is null for path: {} - handshake may fail", path);
            }
        } else if (appScope == null) {
            log.warn("No application scope is bound to the websocket endpoint for path: {}", path);
        } else {
            log.warn("No websocket manager found for application scope: {} path: {}", appScope, path);
        }
        super.modifyHandshake(sec, request, response);
    }

    private static WebSocketScope applicationWebSocketScope(IScope appScope) {
        return appScope.hasAttribute(WSConstants.WS_SCOPE) ? (WebSocketScope) appScope.getAttribute(WSConstants.WS_SCOPE) : null;
    }

    /**
     * Returns the deepest scope that exists on a path when a room below it has to be created to serve the path, without creating
     * anything.
     *
     * @param appScope application scope
     * @param path normalized request path
     * @return parent of the first missing room, or null when existing scopes serve the path
     */
    private static IScope findMissingRoomParent(IScope appScope, String path) {
        String[] paths = path.split("\\/");
        IScope parentScope = appScope;
        for (int i = 2; i < paths.length; i++) {
            IBasicScope existing = parentScope.getBasicScope(paths[i]);
            if (existing == null) {
                return parentScope;
            }
            if (!(existing instanceof IScope)) {
                // held by something else, such as a published stream, so the parent serves the path; see openScope
                return null;
            }
            parentScope = (IScope) existing;
        }
        return null;
    }

    /**
     * Creates the rooms of a path that do not exist yet and returns the websocket scope that serves the path. Only called for paths that
     * need no new room or for connections the application has admitted.
     *
     * @param manager websocket scope manager of the application
     * @param appScope application scope
     * @param path normalized request path, already checked with {@link #isValidRoomPath(String)}
     * @return websocket scope, or null if there is none
     */
    WebSocketScope openScope(WebSocketScopeManager manager, IScope appScope, String path) {
        // split up the path into usable scope names
        String[] paths = path.split("\\/");
        // parent scope is the bound application scope
        IScope parentScope = appScope;
        log.debug("Opening websocket scope of {} for path: {} split: {}", appScope, path, Arrays.toString(paths));
        for (int i = 2; i < paths.length; i++) {
            // child names are shared by all scope types, so a name held by a child that is not a scope, such as the broadcast scope of a
            // published stream, cannot also name a room; the connection is served by the deepest scope that exists, which is the scope
            // that holds that stream
            IBasicScope existing = parentScope.getBasicScope(paths[i]);
            if (existing == null) {
                // false when another handshake or a publisher took the name first, so look again either way
                parentScope.createChildScope(paths[i]);
                existing = parentScope.getBasicScope(paths[i]);
            }
            if (!(existing instanceof IScope)) {
                log.debug("Name {} in {} is held by {}, using {} for path: {}", paths[i], parentScope, existing, parentScope, path);
                break;
            }
            parentScope = (IScope) existing;
        }
        // create and add the websocket scope for the deepest scope reached, which is the app scope when no room applies
        manager.makeScope(parentScope);
        // get the new ws scope, which is registered under the context path of the scope it serves and so differs from the request path
        // when the path ended at a stream name instead of a room
        WebSocketScope scope = manager.getScope(parentScope.getContextPath());
        // copy the listeners from the app websocket scope if available; a scope already is the app websocket scope when the path ended at
        // a stream name directly under the app
        WebSocketScope appWsScope = applicationWebSocketScope(appScope);
        if (appWsScope != null && scope != null && scope != appWsScope) {
            for (IWebSocketDataListener listener : appWsScope.getListeners()) {
                log.debug("Adding listener: {}", listener);
                scope.addListener(listener);
            }
        }
        return scope;
    }

    /**
     * Binds this configurator to the application scope of the given web application, unless it is already bound to an application scope
     * that still has a websocket manager. Called before each handshake so the binding follows an application that has been reloaded.
     *
     * @param servletContext servlet context of the web application served by this configurator
     */
    void bindApplicationScope(ServletContext servletContext) {
        IScope current = applicationScope;
        if (current != null) {
            WebSocketPlugin plugin = (WebSocketPlugin) PluginRegistry.getPlugin(WebSocketPlugin.NAME);
            if (plugin == null || plugin.getManager(current) != null) {
                return;
            }
        }
        IScope resolved = WebSocketPlugin.resolveApplicationScope(servletContext);
        if (resolved != null && resolved != current) {
            log.debug("Binding websocket endpoint to application scope: {}", resolved);
            applicationScope = resolved;
        }
    }

    /**
     * Returns whether the room segments of a request path, those after the application name, may be created as scopes: at most
     * {@link #MAX_ROOM_DEPTH} segments of letters, digits, '.', '_' or '-', up to 64 characters each, and not "." or "..".
     *
     * @param path normalized request path, such as /app/room/subroom
     * @return true if the room segments are acceptable
     */
    static boolean isValidRoomPath(String path) {
        String[] paths = path.split("\\/");
        if (paths.length - 2 > MAX_ROOM_DEPTH) {
            return false;
        }
        for (int i = 2; i < paths.length; i++) {
            String name = paths[i];
            if (!ROOM_NAME.matcher(name).matches() || ".".equals(name) || "..".equals(name)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the application scope this configurator is bound to; handshakes are served by that scope's websocket manager only.
     *
     * @return a {@link org.red5.server.api.scope.IScope} object or null if not bound yet
     */
    public IScope getApplicationScope() {
        return applicationScope;
    }

    /**
     * Binds this configurator to an application scope. When not set, or when the bound scope no longer has a websocket manager, the scope
     * is resolved from the web application's <code>web.scope</code> or <code>web.handler</code> bean before the next handshake.
     *
     * @param applicationScope a {@link org.red5.server.api.scope.IScope} object
     */
    public void setApplicationScope(IScope applicationScope) {
        this.applicationScope = applicationScope;
    }

    /**
     * Returns whether Origin checking is enabled for this web application.
     *
     * @return a boolean
     */
    public boolean isCrossOriginPolicy() {
        return crossOriginPolicy;
    }

    /**
     * Enables or disables Origin checking for this web application; set from the <code>crossOriginPolicy</code> context-param when present.
     *
     * @param crossOriginPolicy a boolean
     */
    public void setCrossOriginPolicy(boolean crossOriginPolicy) {
        this.crossOriginPolicy = crossOriginPolicy;
    }

    /**
     * Returns whether a handshake without an Origin header is accepted while checking is on.
     *
     * @return a boolean
     */
    public boolean isAllowMissingOrigin() {
        return allowMissingOrigin;
    }

    /**
     * Sets whether a handshake without an Origin header is accepted while checking is on; set from the <code>allowMissingOrigin</code>
     * context-param when present.
     *
     * @param allowMissingOrigin a boolean
     */
    public void setAllowMissingOrigin(boolean allowMissingOrigin) {
        this.allowMissingOrigin = allowMissingOrigin;
    }

    /**
     * <p>Getter for the field <code>allowedOrigins</code>.</p>
     *
     * @return an array of {@link java.lang.String} objects
     */
    public String[] getAllowedOrigins() {
        return allowedOrigins;
    }

    /**
     * Sets the allowed origins for this instance; set from the comma-separated <code>allowedOrigins</code> context-param when present.
     *
     * @param allowedOrigins an array of {@link java.lang.String} objects
     */
    public void setAllowedOrigins(String[] allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
        log.debug("allowedOrigins: {}", Arrays.toString(allowedOrigins));
    }

    /**
     * Returns the most websocket connections this web application accepts at once.
     *
     * @return limit or 0 for none
     */
    public int getMaxConnections() {
        return maxConnections;
    }

    /**
     * Sets the most websocket connections this web application accepts at once; further ones are closed with 1013 (try again later). Set
     * from the <code>webSocketMaxConnections</code> context-param when present, otherwise from the red5.websocket.max_connections system
     * property.
     *
     * @param maxConnections limit or 0 for none, the default
     */
    public void setMaxConnections(int maxConnections) {
        this.maxConnections = maxConnections;
    }

    /**
     * Returns the number of rooms beyond which handshakes create no more.
     *
     * @return limit or 0 for none
     */
    public int getMaxRooms() {
        return maxRooms;
    }

    /**
     * Sets the number of rooms in this web application, however they were created, beyond which a websocket handshake creates no more;
     * the connection is closed with 1013 (try again later). Connections to existing rooms are not affected, and rooms that have been empty
     * for a while are removed to make space. Set from the <code>webSocketMaxRooms</code> context-param when present, otherwise from the
     * red5.websocket.max_rooms system property.
     *
     * @param maxRooms limit or 0 for none, the default
     */
    public void setMaxRooms(int maxRooms) {
        this.maxRooms = maxRooms;
    }

    /**
     * Adds a HandshakeModifier implementation to the instances modifiers.
     *
     * @param modifier a {@link org.red5.net.websocket.server.HandshakeModifier} object
     * @return true if added and false otherwise
     */
    public boolean addHandshakeModifier(HandshakeModifier modifier) {
        return handshakeModifiers.add(modifier);
    }

    /**
     * Removes a HandshakeModifier implementation from the instances modifiers.
     *
     * @param modifier a {@link org.red5.net.websocket.server.HandshakeModifier} object
     * @return true if removed and false otherwise
     */
    public boolean removeHandshakeModifier(HandshakeModifier modifier) {
        return handshakeModifiers.remove(modifier);
    }

}

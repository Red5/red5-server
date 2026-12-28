/*
 * RED5 Open Source Flash Server - https://github.com/Red5/ Copyright 2006-2023 by respective authors (see below). All rights reserved. Licensed under the Apache License, Version
 * 2.0 (the "License"); you may not use this file except in compliance with the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0 Unless
 * required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language governing permissions and limitations under the License.
 */

package org.red5.server.net.sse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.red5.net.websocket.server.DefaultServerEndpointConfigurator;
import org.red5.server.api.IServer;
import org.red5.server.api.scope.IGlobalScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.api.sse.ISSEAuthorizationHandler;
import org.red5.server.scope.WebScope;
import org.red5.server.util.ScopeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Servlet that handles Server-Sent Events (SSE) connections.
 * This servlet establishes and manages SSE connections following the W3C
 * Server-Sent Events specification.
 *
 * The servlet supports:
 * - Standard SSE event format with id, event, data, and retry fields
 * - Connection management and cleanup
 * - Integration with Red5 scopes
 * - Async servlet processing for long-lived connections
 *
 * Optional servlet init-params:
 * - allowPost: accept event posts, default false. Posted events only reach connections of this servlet's application.
 * - maxPostBytes: maximum posted body size, default 65536
 * - maxConnections: maximum SSE connections across the server before new ones are refused with 503, default 1000
 * - maxConnectionsPerApplication, maxConnectionsPerAddress, maxConnectionsPerPrincipal: SSE connections allowed for this application, for
 *   one remote address across the server, and for one authenticated user of this application, before new ones are refused with 503,
 *   default 0 for no limit. Behind a proxy the remote address is the proxy's unless the container is set up to resolve it.
 * - requireAuthorization: refuse every request unless the application's handler implements ISSEAuthorizationHandler, default true. Only
 *   "false" turns it off, which lets anyone who can reach the endpoint subscribe, and post if allowPost is set.
 * - cors.enabled: set to false when an external CORS filter is used, default true
 * - allowedOrigins: comma separated origins allowed cross-origin access; "*" allows any origin without credentials. When unset no
 *   CORS headers are sent, so only same-origin pages can use the endpoint.
 *
 * @author Paul Gregoire (mondain@gmail.com)
 */
public class SSEServlet extends HttpServlet implements AsyncListener {

    private static final long serialVersionUID = 1L;

    private static Logger log = LoggerFactory.getLogger(SSEServlet.class);

    private transient WebApplicationContext webAppCtx;

    private transient IServer server;

    private transient WebScope webScope;

    private transient SSEService sseService;

    private transient SSEManager sseManager;

    /** Whether event posts are accepted, from the allowPost init-param. */
    private boolean allowPost;

    /** Maximum accepted size of a posted body in bytes, from the maxPostBytes init-param. */
    private int maxPostBytes = 64 * 1024;

    /** Maximum SSE connections across the server before new ones are refused, from the maxConnections init-param. */
    private int maxConnections = 1000;

    /** Maximum SSE connections of this application, 0 for no limit. */
    private int maxConnectionsPerApplication;

    /** Maximum SSE connections from one remote address, 0 for no limit. */
    private int maxConnectionsPerAddress;

    /** Maximum SSE connections of one authenticated user of this application, 0 for no limit. */
    private int maxConnectionsPerPrincipal;

    /** Whether requests are refused when the application has no authorization handler. */
    private boolean requireAuthorization = true;

    /** Whether the missing handler was reported, so requests cannot fill the log. */
    private final AtomicBoolean missingHandlerLogged = new AtomicBoolean();

    /** Origins granted cross-origin access, from the allowedOrigins init-param. */
    private String[] allowedOrigins = new String[0];

    /** Whether CORS headers are emitted, disabled with the cors.enabled init-param. */
    private boolean corsEnabled = true;

    // maximum length of an event name
    private static final int MAX_EVENT_NAME_LENGTH = 128;

    @Override
    public void init() throws ServletException {
        super.init();
        log.debug("Initializing SSE servlet");
        allowPost = Boolean.parseBoolean(getInitParameter("allowPost"));
        String value = getInitParameter("maxPostBytes");
        if (value != null) {
            maxPostBytes = Integer.parseInt(value.trim());
        }
        value = getInitParameter("maxConnections");
        if (value != null) {
            maxConnections = Integer.parseInt(value.trim());
        }
        value = getInitParameter("maxConnectionsPerApplication");
        if (value != null) {
            maxConnectionsPerApplication = Integer.parseInt(value.trim());
        }
        value = getInitParameter("maxConnectionsPerAddress");
        if (value != null) {
            maxConnectionsPerAddress = Integer.parseInt(value.trim());
        }
        value = getInitParameter("maxConnectionsPerPrincipal");
        if (value != null) {
            maxConnectionsPerPrincipal = Integer.parseInt(value.trim());
        }
        // anything but an explicit false keeps the endpoint closed
        requireAuthorization = !"false".equalsIgnoreCase(StringUtils.trim(getInitParameter("requireAuthorization")));
        corsEnabled = !"false".equalsIgnoreCase(getInitParameter("cors.enabled"));
        value = getInitParameter("allowedOrigins");
        if (value != null) {
            allowedOrigins = Stream.of(value.split(",")).map(String::trim).filter(o -> !o.isEmpty()).toArray(String[]::new);
        }
        ServletContext ctx = getServletContext();
        log.debug("Context path: {}", ctx.getContextPath());
        // Get the web application context
        try {
            webAppCtx = WebApplicationContextUtils.getRequiredWebApplicationContext(ctx);
        } catch (IllegalStateException e) {
            log.debug("Required web application context not found, trying fallback");
            webAppCtx = (WebApplicationContext) ctx.getAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE);
        }
        if (webAppCtx != null) {
            // Get the Red5 server instance
            server = (IServer) webAppCtx.getBean("red5.server");
            // get the application scope
            webScope = (WebScope) webAppCtx.getBean("web.scope");
            sseService = (SSEService) webScope.getServiceHandler(SSEService.BEAN_NAME);
            if (sseService != null) {
                sseManager = sseService.getSseManager();
                if (sseManager == null) {
                    log.warn("SSEManager not available from SSEService");
                }
            } else {
                log.info("SSEService not available from WebScope");
            }
            log.info("SSE servlet initialized successfully");
        } else {
            log.warn("No web application context available");
        }
    }

    @Override
    public void destroy() {
        log.debug("Destroying SSE servlet");
        super.destroy();
    }

    @Override
    protected void doOptions(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // Handle CORS preflight
        handleCORS(req, resp);
        resp.setStatus(HttpServletResponse.SC_OK);
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        log.debug("SSE connection request from: {} {}", req.getRemoteAddr(), req.getRequestURI());
        // Validate that this is an SSE request
        String accept = req.getHeader("Accept");
        if (accept == null || !accept.contains("text/event-stream")) {
            log.debug("Request does not accept text/event-stream, rejecting");
            resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "This endpoint only supports Server-Sent Events");
            return;
        }
        // Handle CORS preflight if needed
        handleCORS(req, resp);
        // Get the scope for this connection
        IScope scope = getScope(req);
        if (scope == null) {
            log.warn("No scope available for SSE connection");
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Scope not available");
            return;
        }
        if (sseManager == null) {
            log.warn("SSE manager not available for SSE connection");
            resp.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "SSE service not available");
            return;
        }
        if (!isAuthorized(scope, handler -> handler.sseSubscribe(req, scope))) {
            log.info("SSE subscription to {} refused for {}", scope.getName(), req.getRemoteAddr());
            refuse(resp, HttpServletResponse.SC_FORBIDDEN, "Not authorized");
            return;
        }
        // Generate an unguessable connection ID, since it addresses the connection
        String connectionId = RandomStringUtils.secure().nextAlphanumeric(24);
        // lets the async listener find the connection to clean up
        req.setAttribute("sse.connectionId", connectionId);
        String principalName = req.getUserPrincipal() != null ? req.getUserPrincipal().getName() : null;
        String remoteAddress = req.getRemoteAddr();
        // the manager is shared by all SSE servlets
        SSEConnection sseConnection = sseManager.addConnectionIf(() -> hasCapacity(scope, remoteAddress, principalName), () -> {
            // Start async processing
            AsyncContext asyncContext = req.startAsync();
            asyncContext.setTimeout(0); // No timeout, managed by SSEManager
            asyncContext.addListener(this);
            return new SSEConnection(connectionId, asyncContext, resp, scope, remoteAddress, principalName);
        });
        if (sseConnection == null) {
            refuse(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Too many connections");
            return;
        }
        // Send initial connection confirmation
        sseConnection.sendEvent("connection", "connected: " + connectionId);
        log.info("Established SSE connection: {} for scope: {}", connectionId, scope.getName());
    }

    /**
     * Sends an error response. A client that is already gone needs none.
     */
    private static void refuse(HttpServletResponse resp, int status, String message) {
        try {
            resp.sendError(status, message);
        } catch (IOException e) {
            log.debug("Could not send status {}", status, e);
        }
    }

    private long countConnections(Predicate<SSEConnection> filter) {
        return sseManager.getAllConnections().stream().filter(filter).count();
    }

    /**
     * Returns whether another connection fits within the limits. Only called by the manager while it holds its lock.
     */
    private boolean hasCapacity(IScope scope, String remoteAddress, String principalName) {
        if (sseManager.getConnectionCount() >= maxConnections) {
            log.warn("SSE connection limit of {} reached, refusing {}", maxConnections, remoteAddress);
            return false;
        }
        if (maxConnectionsPerApplication > 0 && countConnections(c -> scope.equals(c.getScope())) >= maxConnectionsPerApplication) {
            log.warn("SSE connection limit of {} for application {} reached, refusing {}", maxConnectionsPerApplication, scope.getName(), remoteAddress);
            return false;
        }
        if (maxConnectionsPerAddress > 0 && remoteAddress != null && countConnections(c -> remoteAddress.equals(c.getRemoteAddress())) >= maxConnectionsPerAddress) {
            log.warn("SSE connection limit of {} per address reached, refusing {}", maxConnectionsPerAddress, remoteAddress);
            return false;
        }
        // user names are only unique within an application
        if (maxConnectionsPerPrincipal > 0 && principalName != null && countConnections(c -> scope.equals(c.getScope()) && principalName.equals(c.getPrincipalName())) >= maxConnectionsPerPrincipal) {
            log.warn("SSE connection limit of {} per user reached, refusing {}", maxConnectionsPerPrincipal, remoteAddress);
            return false;
        }
        return true;
    }

    /**
     * Asks the application's authorization handler. Without one the answer is no, unless authorization is not required.
     */
    private boolean isAuthorized(IScope scope, Predicate<ISSEAuthorizationHandler> decision) {
        ISSEAuthorizationHandler handler = (ISSEAuthorizationHandler) ScopeUtils.getScopeService(scope, ISSEAuthorizationHandler.class);
        if (handler == null) {
            if (requireAuthorization && missingHandlerLogged.compareAndSet(false, true)) {
                log.warn("Refusing SSE requests for {}: its handler does not implement ISSEAuthorizationHandler. Implement it to decide who may connect, or set the requireAuthorization init-param of the SSE servlet to false to let anyone connect", scope.getName());
            }
            return !requireAuthorization;
        }
        try {
            return decision.test(handler);
        } catch (RuntimeException e) {
            log.warn("SSE authorization failed for {}, refusing", scope.getName(), e);
            return false;
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        log.debug("SSE event post request from: {} {}", req.getRemoteAddr(), req.getRequestURI());
        // Handle CORS
        handleCORS(req, resp);
        if (!allowPost) {
            resp.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Event posting is disabled");
            return;
        }
        // Validate content type
        String contentType = req.getContentType();
        if (contentType == null || !contentType.toLowerCase().contains("application/json")) {
            resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Content-Type must be application/json");
            return;
        }
        // Check if SSE manager is available
        if (sseManager == null) {
            log.warn("SSE manager not available for event posting");
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SSE service not available");
            return;
        }
        try {
            // Read request body, bounded regardless of the declared Content-Length
            if (req.getContentLengthLong() > maxPostBytes) {
                resp.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "Request body too large");
                return;
            }
            String jsonBody = readBody(req.getInputStream(), maxPostBytes);
            if (jsonBody == null) {
                resp.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "Request body too large");
                return;
            }
            if (jsonBody.isEmpty()) {
                resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Request body is required");
                return;
            }
            // Parse JSON manually (simple parsing for basic event structure)
            SSEEventRequest eventRequest = parseEventRequest(jsonBody);
            if (eventRequest == null) {
                resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid JSON format or missing required fields");
                return;
            }
            if (eventRequest.event.length() > MAX_EVENT_NAME_LENGTH) {
                resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Event name too long");
                return;
            }
            // posts only reach connections of this servlet's application
            IScope appScope = getScope(req);
            if (appScope == null) {
                resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Scope not available");
                return;
            }
            int successCount = 0;
            boolean toConnection = eventRequest.connectionId != null && !eventRequest.connectionId.isEmpty();
            IScope targetScope = appScope;
            if (!toConnection && eventRequest.scope != null && !eventRequest.scope.isEmpty()) {
                // Send to specific scope within this application
                targetScope = resolveScope(eventRequest.scope);
                if (targetScope == null) {
                    resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Scope not found: " + eventRequest.scope);
                    return;
                }
                if (!appScope.equals(ScopeUtils.findApplication(targetScope))) {
                    resp.sendError(HttpServletResponse.SC_FORBIDDEN, "Scope is outside this application");
                    return;
                }
            }
            final IScope publishScope = targetScope;
            // the application's handler decides, also for its inner scopes
            if (!isAuthorized(appScope, handler -> handler.ssePublish(req, publishScope, toConnection ? eventRequest.connectionId : null, eventRequest.event))) {
                log.info("SSE event post to {} refused for {}", publishScope.getName(), req.getRemoteAddr());
                resp.sendError(HttpServletResponse.SC_FORBIDDEN, "Not authorized");
                return;
            }
            // Handle different event targets
            if (toConnection) {
                // Send to specific connection
                SSEConnection target = sseManager.getConnection(eventRequest.connectionId);
                boolean success = target != null && appScope.equals(target.getScope()) && target.sendEvent(eventRequest.event, eventRequest.data);
                successCount = success ? 1 : 0;
                log.debug("Sent event '{}' to connection '{}': {}", eventRequest.event, eventRequest.connectionId, success);
            } else {
                // Broadcast to the connections of the given scope, or of this application
                successCount = sseManager.broadcastEventToScope(publishScope, eventRequest.event, eventRequest.data);
                log.debug("Broadcast event '{}' to scope '{}': {} connections", eventRequest.event, publishScope.getName(), successCount);
            }
            // Return success response
            resp.setStatus(HttpServletResponse.SC_OK);
        } catch (Exception e) {
            log.warn("Error processing SSE event post: {}", e.getMessage(), e);
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Error processing event");
        }
    }

    /**
     * Reads a request body up to a byte limit.
     *
     * @param in request input
     * @param limit maximum bytes
     * @return body as UTF-8, or null when it exceeds the limit
     * @throws IOException on read failure
     */
    static String readBody(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buf = new byte[4096];
        int total = 0, read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > limit) {
                return null;
            }
            out.write(buf, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /**
     * Handles CORS headers for cross-origin requests. Only origins in the allowedOrigins init-param are granted access; credentials
     * are only allowed for explicitly listed origins, never for "*".
     */
    @SuppressWarnings("null")
    private void handleCORS(HttpServletRequest req, HttpServletResponse resp) {
        String origin = corsEnabled ? req.getHeader("Origin") : null;
        if (origin != null) {
            for (String allowed : allowedOrigins) {
                if ("*".equals(allowed)) {
                    resp.setHeader("Access-Control-Allow-Origin", "*");
                    break;
                }
                if (DefaultServerEndpointConfigurator.originMatches(allowed, origin)) {
                    resp.setHeader("Access-Control-Allow-Origin", origin);
                    resp.setHeader("Access-Control-Allow-Credentials", "true");
                    resp.addHeader("Vary", "Origin");
                    break;
                }
            }
        }
        if (corsEnabled) {
            resp.setHeader("Access-Control-Allow-Methods", allowPost ? "GET, POST, OPTIONS" : "GET, OPTIONS");
            resp.setHeader("Access-Control-Allow-Headers", "Accept, Cache-Control, Last-Event-ID, Content-Type");
            resp.setHeader("Access-Control-Max-Age", "3600");
        }
        // Ensure web application context is available
        if (webAppCtx == null) {
            ServletContext ctx = getServletContext();
            try {
                webAppCtx = WebApplicationContextUtils.getRequiredWebApplicationContext(ctx);
            } catch (IllegalStateException e) {
                webAppCtx = (WebApplicationContext) ctx.getAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE);
            }
            if (webAppCtx != null) {
                // Get the Red5 server instance
                server = (IServer) webAppCtx.getBean("red5.server");
                // get the application scope
                webScope = (WebScope) webAppCtx.getBean("web.scope");
                sseService = (SSEService) webScope.getServiceHandler(SSEService.BEAN_NAME);
                if (sseService != null) {
                    sseManager = sseService.getSseManager();
                    if (sseManager == null) {
                        log.warn("SSEManager not available from SSEService");
                    }
                } else {
                    log.info("SSEService not available from WebScope");
                }
                log.info("SSE servlet initialized successfully");
            } else {
                log.warn("No web application context available");
            }
        }
    }

    /**
     * Gets the scope for the current request.
     */
    private IScope getScope(HttpServletRequest req) {
        if (webScope == null) {
            log.warn("Web scope is not available");
            return null;
        }
        IGlobalScope globalScope = server.getGlobal("default");
        if (globalScope == null) {
            log.warn("Global scope is not available");
            return null;
        }
        String path = req.getContextPath();
        log.debug("Request context path: {} path info: {}", path, req.getPathInfo());
        if (path == null || path.equals("/")) {
            // Default to root application
            return ScopeUtils.resolveScope(globalScope, "/live");
        } else {
            // Extract application name from path
            String[] parts = path.split("/");
            if (parts.length > 1) {
                String appName = parts[1];
                IScope appScope = ScopeUtils.resolveScope(globalScope, appName);
                if (appScope != null && ScopeUtils.isApp(appScope)) {
                    return appScope;
                } else {
                    log.warn("Application scope '{}' not found, defaulting to 'live'", appName);
                    return ScopeUtils.resolveScope(globalScope, "/live");
                }
            } else {
                log.warn("Invalid path info '{}', defaulting to 'live'", path);
                return ScopeUtils.resolveScope(globalScope, "/live");
            }
        }
    }

    // AsyncListener implementation

    @Override
    public void onComplete(AsyncEvent event) throws IOException {
        log.debug("Async context completed");
        cleanupConnection(event);
    }

    @Override
    public void onTimeout(AsyncEvent event) throws IOException {
        log.debug("Async context timed out");
        cleanupConnection(event);
    }

    @Override
    public void onError(AsyncEvent event) throws IOException {
        log.debug("Async context error: {}", event.getThrowable() != null ? event.getThrowable().getMessage() : "unknown");
        cleanupConnection(event);
    }

    @Override
    public void onStartAsync(AsyncEvent event) throws IOException {
        log.trace("Async context started");
    }

    /**
     * Cleans up connection resources when async context ends.
     */
    private void cleanupConnection(AsyncEvent event) {
        try {
            AsyncContext asyncContext = event.getAsyncContext();
            if (asyncContext != null) {
                HttpServletRequest req = (HttpServletRequest) asyncContext.getRequest();
                String connectionId = (String) req.getAttribute("sse.connectionId");
                if (connectionId != null && sseManager != null) {
                    SSEConnection connection = sseManager.removeConnection(connectionId);
                    if (connection != null) {
                        connection.close();
                        log.debug("Cleaned up SSE connection: {}", connectionId);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Error during connection cleanup: {}", e.getMessage());
        }
    }

    /**
     * Gets the SSE manager for this servlet.
     *
     * @return the SSE manager
     */
    public SSEManager getSseManager() {
        return sseManager;
    }

    /**
     * Parses a JSON event request into an SSEEventRequest object.
     * Simple JSON parser for basic event structure.
     */
    private SSEEventRequest parseEventRequest(String json) {
        try {
            // trim whitespace and validate basic JSON structure
            json = json.trim();
            if (json.startsWith("{") && json.endsWith("}")) {
                JsonObject jsonObject = JsonParser.parseString(json).getAsJsonObject();
                if (jsonObject != null) {
                    log.debug("Parsed JSON successfully: {}", jsonObject.toString());
                    SSEEventRequest request = new SSEEventRequest();
                    jsonObject.entrySet().forEach(entry -> {
                        String key = entry.getKey();
                        String value = entry.getValue().isJsonObject() ? entry.getValue().toString() : entry.getValue().getAsString();
                        log.debug("JSON field: {} = {}", key, value);
                        switch (key) {
                            case "event":
                                request.event = value;
                                break;
                            case "data":
                                request.data = value;
                                break;
                            case "connectionId":
                                request.connectionId = value;
                                break;
                            case "scope":
                                request.scope = value;
                                break;
                        }
                    });
                    // Validate required fields
                    if (request.event != null && request.data != null) {
                        log.debug("Parsed event request: event='{}', data='{}'", request.event, request.data);
                        return request;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Error parsing event request JSON: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Resolves a scope by name.
     */
    private IScope resolveScope(String scopeName) {
        if (server == null) {
            return null;
        }
        IGlobalScope globalScope = server.getGlobal("default");
        if (globalScope == null) {
            return null;
        }
        return ScopeUtils.resolveScope(globalScope, scopeName);
    }

    /**
     * Simple data class for SSE event requests.
     */
    private static class SSEEventRequest {
        String event;

        String data;

        String connectionId; // Optional: target specific connection

        String scope; // Optional: target specific scope
    }

}
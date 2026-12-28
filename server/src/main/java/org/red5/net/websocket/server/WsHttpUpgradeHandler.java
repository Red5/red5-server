package org.red5.net.websocket.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler;
import org.apache.coyote.http11.upgrade.UpgradeInfo;
import org.apache.tomcat.util.net.AbstractEndpoint.Handler.SocketState;
import org.apache.tomcat.util.net.SSLSupport;
import org.apache.tomcat.util.net.SocketEvent;
import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.websocket.Constants;
import org.apache.tomcat.websocket.Transformation;
import org.apache.tomcat.websocket.WsIOException;
import org.apache.tomcat.websocket.WsSession;
import org.red5.net.websocket.WSConstants;
import org.red5.net.websocket.WebSocketConnection;
import org.red5.net.websocket.WebSocketScope;
import org.red5.net.websocket.WebSocketScopeManager;
import org.red5.server.api.scope.IBasicScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.api.websocket.IWebSocketAwareHandler;
import org.red5.server.util.ScopeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.WebConnection;
import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Extension;
import jakarta.websocket.server.ServerEndpointConfig;

/**
 * Servlet 3.1 HTTP upgrade handler for WebSocket connections.
 *
 * @author mondain
 */
public class WsHttpUpgradeHandler implements InternalHttpUpgradeHandler {

    private Logger log = LoggerFactory.getLogger(WsHttpUpgradeHandler.class); // must not be static

    private final boolean isTrace = log.isTraceEnabled(), isDebug = log.isDebugEnabled();

    private static final StringManager sm = StringManager.getManager(WsHttpUpgradeHandler.class);

    // how long a refused client gets to answer the close message before its socket is closed
    static long refusedCloseTimeout = Long.getLong(Constants.SESSION_CLOSE_TIMEOUT_PROPERTY, 5000L);

    private final ClassLoader applicationClassLoader;

    private SocketWrapperBase<?> socketWrapper;

    // added at tc 8.5.61
    private UpgradeInfo upgradeInfo = new UpgradeInfo();

    private Endpoint ep;

    private ServerEndpointConfig endpointConfig;

    private DefaultWsServerContainer webSocketContainer;

    private WsHandshakeRequest handshakeRequest;

    private List<Extension> negotiatedExtensions;

    private String subProtocol;

    private Transformation transformation;

    private Map<String, String> pathParameters;

    private boolean secure;

    private WebConnection connection;

    private WsRemoteEndpointImplServer wsRemoteEndpointServer;

    private WsFrameServer wsFrame;

    private WsSession wsSession;

    private long lastTimeoutCheck = System.currentTimeMillis();

    private long lastReadBytes, lastWrittenBytes;

    // when the connection was refused, or 0 if it was not
    private volatile long refusedTime;

    private transient WebSocketScopeManager manager;

    private transient WebSocketScope scope;

    private transient WebSocketConnection conn;

    /**
     * <p>Constructor for WsHttpUpgradeHandler.</p>
     */
    public WsHttpUpgradeHandler() {
        applicationClassLoader = Thread.currentThread().getContextClassLoader();
    }

    /** {@inheritDoc} */
    @Override
    public void setSocketWrapper(SocketWrapperBase<?> socketWrapper) {
        this.socketWrapper = socketWrapper;
    }

    /**
     * <p>preInit.</p>
     *
     * @param ep a {@link jakarta.websocket.Endpoint} object
     * @param endpointConfig a {@link jakarta.websocket.EndpointConfig} object
     * @param wsc a {@link org.red5.net.websocket.server.DefaultWsServerContainer} object
     * @param handshakeRequest a {@link org.red5.net.websocket.server.WsHandshakeRequest} object
     * @param negotiatedExtensionsPhase2 a {@link java.util.List} object
     * @param subProtocol a {@link java.lang.String} object
     * @param transformation a {@link org.apache.tomcat.websocket.Transformation} object
     * @param pathParameters a {@link java.util.Map} object
     * @param secure a boolean
     */
    public void preInit(Endpoint ep, EndpointConfig endpointConfig, DefaultWsServerContainer wsc, WsHandshakeRequest handshakeRequest, List<Extension> negotiatedExtensionsPhase2, String subProtocol, Transformation transformation, Map<String, String> pathParameters, boolean secure) {
        this.ep = ep;
        this.endpointConfig = (ServerEndpointConfig) endpointConfig;
        this.webSocketContainer = wsc;
        this.handshakeRequest = handshakeRequest;
        this.negotiatedExtensions = negotiatedExtensionsPhase2;
        this.subProtocol = subProtocol;
        this.transformation = transformation;
        this.pathParameters = pathParameters;
        this.secure = secure;
        String httpSessionId = null;
        Object session = handshakeRequest.getHttpSession();
        if (session != null) {
            httpSessionId = ((HttpSession) session).getId();
            log.debug("pre-init with http session id: {}", httpSessionId);
        } else {
            log.debug("pre-init without http session");
        }
        // user props
        Map<String, Object> userProps = endpointConfig.getUserProperties();
        // get the ws scope manager from user props
        manager = (WebSocketScopeManager) userProps.get(WSConstants.WS_MANAGER);
        // get ws scope from user props
        scope = (WebSocketScope) userProps.get(WSConstants.WS_SCOPE);
    }

    /** {@inheritDoc} */
    @Override
    public void init(WebConnection connection) {
        if (ep != null) {
            String httpSessionId = null;
            Object session = handshakeRequest.getHttpSession();
            if (session != null) {
                httpSessionId = ((HttpSession) session).getId();
                log.debug("init with http session id: {}", httpSessionId);
            } else {
                log.debug("init without http session");
            }
            // Need to call onOpen using the web application's class loader
            // Create the frame using the application's class loader so it can pick up application specific config from the ServerContainerImpl
            Thread t = Thread.currentThread();
            ClassLoader cl = t.getContextClassLoader();
            t.setContextClassLoader(applicationClassLoader);
            try {
                // instance a remote endpoint server
                wsRemoteEndpointServer = new WsRemoteEndpointImplServer(socketWrapper, upgradeInfo);
                if (isTrace) {
                    log.trace("New connection 1 {}", wsRemoteEndpointServer);
                    log.trace("WS session pre-ctor - wsRemoteEndpointServer: {}, webSocketContainer: {}, handshakeRequest.getRequestURI: {}, handshakeRequest.getParameterMap: {}, handshakeRequest.getUserPrincipal: {}, httpSessionId: {}, negotiatedExtensions: {}, secure: {}, endpointConfig: {}", wsRemoteEndpointServer, webSocketContainer, handshakeRequest.getRequestURI().getPath(),
                            handshakeRequest.getParameterMap().keySet(), handshakeRequest.getUserPrincipal(), httpSessionId, negotiatedExtensions, secure, endpointConfig);
                }
                // ClientEndpointHolder clientEndpoint = new EndpointHolder(ep);
                wsSession = new WsSession(wsRemoteEndpointServer, webSocketContainer, handshakeRequest.getRequestURI(), handshakeRequest.getParameterMap(), handshakeRequest.getQueryString(), handshakeRequest.getUserPrincipal(), httpSessionId, negotiatedExtensions, subProtocol, pathParameters, secure, endpointConfig);
                wsFrame = new WsFrameServer(socketWrapper, upgradeInfo, wsSession, transformation, applicationClassLoader);
                // WsFrame adds the necessary final transformations. Copy the completed transformation chain to the remote end point.
                wsRemoteEndpointServer.setTransformation(wsFrame.getTransformation());
                if (scope == null || manager == null) {
                    log.warn("No websocket scope for {}, rejecting connection", handshakeRequest.getRequestURI().getPath());
                    reject(CloseCodes.CANNOT_ACCEPT, "No such scope");
                    return;
                }
                // the path asked for, which is where the connection counts until it is in its scope
                String requestedPath = scope.getPath();
                DefaultServerEndpointConfigurator limits = endpointConfig.getConfigurator() instanceof DefaultServerEndpointConfigurator configurator ? configurator : null;
                if (!manager.beginOpen(requestedPath, limits != null ? limits.getMaxConnections() : 0)) {
                    log.warn("WebSocket connection limit of {} reached for {}, rejecting", limits.getMaxConnections(), manager.getApplication().getName());
                    reject(CloseCodes.TRY_AGAIN_LATER, "Too many connections");
                    return;
                }
                // rooms created for this connection, outermost first
                List<IScope> createdRooms = new ArrayList<>();
                boolean opened = false;
                try {
                    opened = open(limits, createdRooms);
                } finally {
                    manager.endOpen(requestedPath);
                    if (!opened) {
                        // innermost first; a room that something else has started to use stays
                        for (int i = createdRooms.size() - 1; i >= 0; i--) {
                            manager.removeEmptyRoom(createdRooms.get(i), 0L);
                        }
                    }
                }
            } catch (DeploymentException e) {
                throw new IllegalArgumentException(e);
            } finally {
                t.setContextClassLoader(cl);
            }
        } else {
            throw new IllegalStateException(sm.getString("wsHttpUpgradeHandler.noPreInit"));
        }
    }

    /**
     * Asks the application to admit the connection, then creates the rooms it needs and joins it to its scope. Whatever was done is undone
     * when the connection is refused or fails to open, except for the created rooms, which the caller removes.
     *
     * @return true if the connection is open
     */
    private boolean open(DefaultServerEndpointConfigurator limits, List<IScope> createdRooms) throws DeploymentException {
        // create a ws connection instance
        conn = new WebSocketConnection(scope, wsSession);
        // set ip and port
        conn.setAttribute(WSConstants.WS_HEADER_REMOTE_IP, socketWrapper.getRemoteAddr());
        conn.setAttribute(WSConstants.WS_HEADER_REMOTE_PORT, socketWrapper.getRemotePort());
        // add the request headers
        conn.setHeaders(handshakeRequest.getHeaders());
        // let the application decide before the connection joins or creates any application state
        IWebSocketAwareHandler handler = (IWebSocketAwareHandler) ScopeUtils.getScopeService(scope.getScope(), IWebSocketAwareHandler.class);
        if (handler != null) {
            boolean admitted;
            try {
                admitted = handler.appConnect(conn, new Object[] { handshakeRequest.getParameterMap() });
            } catch (RuntimeException e) {
                log.warn("appConnect failed for {}, rejecting", wsSession.getId(), e);
                admitted = false;
            }
            if (!admitted) {
                log.info("WebSocket connection {} to {} rejected by the application", wsSession.getId(), scope.getPath());
                reject(CloseCodes.VIOLATED_POLICY, "Connection rejected");
                return false;
            }
            conn.setAttribute(WSConstants.WS_APP_CONNECTED, Boolean.TRUE);
        }
        // get the endpoint path to use in registration since we're a server
        String path = endpointConfig.getPath();
        boolean registered = false, added = false;
        try {
            if (scope instanceof PendingWebSocketScope pending && !createRooms(limits, pending, createdRooms)) {
                log.warn("Room limit of {} reached for {}, rejecting connection {}", limits.getMaxRooms(), manager.getApplication().getName(), wsSession.getId());
                rollback(handler, CloseCodes.TRY_AGAIN_LATER, "Too many rooms");
                return false;
            }
            // add the connection to the user props
            endpointConfig.getUserProperties().put(WSConstants.WS_CONNECTION, conn);
            // must be added to the session as well since the session ctor copies from the endpoint and doesnt update
            wsSession.getUserProperties().put(WSConstants.WS_CONNECTION, conn);
            // set connected flag
            conn.setConnected();
            // fire endpoint handler
            ep.onOpen(wsSession, endpointConfig);
            webSocketContainer.registerSession(path, wsSession);
            registered = true;
            // add the connection to the manager
            manager.addConnection(conn);
            added = true;
            return true;
        } catch (RuntimeException e) {
            log.warn("WebSocket connection {} failed to open, rolling back", wsSession.getId(), e);
            // a listener may have thrown after the connection was added to its scope
            if (added || scope.getConns().contains(conn)) {
                manager.removeConnection(conn);
            }
            if (registered) {
                webSocketContainer.unregisterSession(path, wsSession);
            }
            rollback(handler, CloseCodes.UNEXPECTED_CONDITION, "Open failed");
            return false;
        }
    }

    /**
     * Creates the missing rooms of an admitted connection and moves the connection to the resulting websocket scope.
     *
     * @return false if the application has no space for more rooms
     */
    private boolean createRooms(DefaultServerEndpointConfigurator limits, PendingWebSocketScope pending, List<IScope> createdRooms) {
        IScope appScope = manager.getApplication();
        String[] names = pending.getPath().split("/");
        // one connection creates rooms at a time, so the limit holds and each room is known to one creator
        synchronized (manager) {
            int missing = 0;
            IScope parent = appScope;
            for (int i = 2; i < names.length; i++) {
                IBasicScope child = parent != null ? parent.getBasicScope(names[i]) : null;
                if (child != null && !(child instanceof IScope)) {
                    // a stream took the name meanwhile, its parent serves the connection
                    break;
                }
                parent = (IScope) child;
                if (parent == null) {
                    missing++;
                }
            }
            if (missing > 0 && !manager.hasRoomSpace(limits.getMaxRooms(), missing)) {
                return false;
            }
            int existing = names.length - 2 - missing;
            try {
                WebSocketScope opened = limits.openScope(manager, appScope, pending.getPath());
                if (opened == null) {
                    throw new IllegalStateException("No websocket scope for " + pending.getPath());
                }
                // listeners the application added while deciding, besides the application's own
                pending.getListeners().forEach(opened::addListener);
                conn.setScope(opened);
                endpointConfig.getUserProperties().put(WSConstants.WS_SCOPE, opened);
                scope = opened;
            } finally {
                if (missing > 0) {
                    IBasicScope room = appScope;
                    for (int i = 2; i < names.length && room instanceof IScope current; i++) {
                        room = current.getBasicScope(names[i]);
                        if (room instanceof IScope created && i - 2 >= existing) {
                            createdRooms.add(created);
                        }
                    }
                }
            }
        }
        return true;
    }

    private void rollback(IWebSocketAwareHandler handler, CloseCodes code, String reason) {
        if (handler != null) {
            try {
                handler.appDisconnect(conn);
            } catch (RuntimeException e) {
                log.debug("appDisconnect failed during rollback", e);
            }
            conn.removeAttribute(WSConstants.WS_APP_CONNECTED);
        }
        if (conn.isConnected()) {
            conn.close(code, reason);
        } else {
            reject(code, reason);
        }
    }

    private void reject(CloseCodes code, String reason) {
        refusedTime = System.currentTimeMillis();
        try {
            wsSession.close(new CloseReason(code, reason));
        } catch (IOException e) {
            log.debug("Exception closing rejected session", e);
        }
    }

    /** {@inheritDoc} */
    @Override
    public SocketState upgradeDispatch(SocketEvent status) {
        switch (status) {
            case OPEN_READ:
                try {
                    return wsFrame.notifyDataAvailable();
                } catch (WsIOException ws) {
                    close(ws.getCloseReason());
                } catch (IOException ioe) {
                    onError(ioe);
                    CloseReason cr = new CloseReason(CloseCodes.CLOSED_ABNORMALLY, ioe.getMessage());
                    close(cr);
                }
                return SocketState.CLOSED;
            case OPEN_WRITE:
                wsRemoteEndpointServer.onWritePossible(false);
                break;
            case STOP:
                CloseReason cr = new CloseReason(CloseCodes.GOING_AWAY, sm.getString("wsHttpUpgradeHandler.serverStop"));
                try {
                    wsSession.close(cr);
                } catch (IOException ioe) {
                    onError(ioe);
                    cr = new CloseReason(CloseCodes.CLOSED_ABNORMALLY, ioe.getMessage());
                    close(cr);
                    return SocketState.CLOSED;
                }
                break;
            case ERROR:
                String msg = sm.getString("wsHttpUpgradeHandler.closeOnError");
                wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, msg), new CloseReason(CloseCodes.CLOSED_ABNORMALLY, msg));
                //$FALL-THROUGH$
            case CONNECT_FAIL:
            case DISCONNECT:
            case TIMEOUT:
                return SocketState.CLOSED;
        }
        if (wsFrame.isOpen()) {
            return SocketState.UPGRADED;
        } else {
            return SocketState.CLOSED;
        }
    }

    /** {@inheritDoc} */
    @Override
    public void pause() {
        // NO-OP
    }

    /** {@inheritDoc} */
    @Override
    public UpgradeInfo getUpgradeInfo() {
        return upgradeInfo;
    }

    /** {@inheritDoc} */
    @Override
    public void destroy() {
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception e) {
                log.error(sm.getString("wsHttpUpgradeHandler.destroyFailed"), e);
            } finally {
                connection = null;
            }
        }
    }

    private void onError(Throwable throwable) {
        if (isDebug) {
            log.debug("onError for ws id: {}", wsSession.getId(), throwable);
        }
        // Need to call onError using the web application's class loader
        Thread t = Thread.currentThread();
        ClassLoader cl = t.getContextClassLoader();
        t.setContextClassLoader(applicationClassLoader);
        try {
            ep.onError(wsSession, throwable);
        } finally {
            t.setContextClassLoader(cl);
        }
    }

    private void close(CloseReason cr) {
        if (wsSession != null) {
            if (wsSession.isClosed()) {
                log.info("Session already closed: {}", wsSession.getId());
            } else {
                if (isDebug) {
                    log.debug("close for ws id: {} reason: {}", wsSession.getId(), cr);
                }
                /*
                * Any call to this method is a result of a problem reading from the client. At this point that state of the
                * connection is unknown. Attempt to send a close frame to the client and then close the socket immediately.
                * There is no point in waiting for a close frame from the client because there is no guarantee that we can
                * recover from whatever messed up state the client put the connection into.
                */
                wsSession.onClose(cr);
            }
        } else {
            log.warn("Session is null in close");
        }
    }

    /** {@inheritDoc} */
    @Override
    public void setSslSupport(SSLSupport sslSupport) {
        // NO-OP. WebSocket has no requirement to access the TLS information associated with the underlying connection.
    }

    /**
     * {@inheritDoc}
     *
     * Check to see if the timeout has expired and process a timeout if that is the case. Note: The name of this method
     * originated with the Servlet 3.0 asynchronous processing but evolved over time to represent a timeout that is
     * triggered independently of the socket read/write timeouts.
     */
    @Override
    public void timeoutAsync(long now) {
        log.trace("timeoutAsync: {} on session: {}", now, wsSession);
        if (wsSession != null) {
            // If the underlying WsSession was closed by Tomcat, any further accessor (e.g.
            // getUserProperties, getMaxIdleTimeout) throws IllegalStateException. The Tomcat
            // scheduler keeps invoking timeoutAsync once per second, so without this guard the
            // server log fills up forever with the same stack. See issue #436.
            if (wsSession.isClosed()) {
                if (isDebug) {
                    log.debug("timeoutAsync: dropping closed ws session ref");
                }
                wsSession = null;
                return;
            }
            if (refusedTime > 0) {
                // the session was never registered, so nothing else closes the socket of a client that ignores the close message
                if (now < 0 || now - refusedTime > refusedCloseTimeout) {
                    log.debug("Closing socket of refused session: {}", wsSession.getId());
                    wsSession = null;
                    socketWrapper.close();
                }
                return;
            }
            try {
                final String wsSessionId = wsSession.getId();
                if (isDebug) {
                    log.debug("timeoutAsync: {}ms on session id: {} at {}", now - lastTimeoutCheck, wsSessionId, scope.getPath());
                }
                // negative now means always treat as expired
                if (now > 0) {
                    long checkDelta = now - lastTimeoutCheck;
                    long readBytes = conn.getReadBytes(), writtenBytes = conn.getWrittenBytes();
                    log.info("timeoutAsync: {}ms on session id: {} read: {} written: {}", checkDelta, wsSessionId, readBytes, writtenBytes);
                    Map<String, Object> props = wsSession.getUserProperties();
                    log.debug("Session properties: {}", props);
                    long maxIdleTimeout = wsSession.getMaxIdleTimeout();
                    long readTimeout = (long) props.get(Constants.READ_IDLE_TIMEOUT_MS);
                    long writeTimeout = (long) props.get(Constants.WRITE_IDLE_TIMEOUT_MS);
                    log.debug("Session timeouts - max: {} read: {} write: {}", maxIdleTimeout, readTimeout, writeTimeout);
                    if (maxIdleTimeout > 0) {
                        if (checkDelta > maxIdleTimeout && (readBytes == lastReadBytes || writtenBytes == lastWrittenBytes)) {
                            log.info("Max idle timeout: {}ms on session id: {}", checkDelta, wsSessionId);
                            conn.close(CloseCodes.GOING_AWAY, "Max idle timeout");
                        }
                    } else {
                        if (readTimeout > 0) {
                            if (readBytes == lastReadBytes) {
                                if (checkDelta > readTimeout) {
                                    log.info("Read timeout: {}ms on session id: {}", checkDelta, wsSessionId);
                                    conn.close(CloseCodes.GOING_AWAY, "Read timeout");
                                }
                            }
                        }
                        if (writeTimeout > 0) {
                            if (writtenBytes == lastWrittenBytes) {
                                if (checkDelta > writeTimeout) {
                                    log.info("Write timeout: {}ms on session id: {}", checkDelta, wsSessionId);
                                    conn.close(CloseCodes.GOING_AWAY, "Write timeout");
                                }
                            }
                        }
                    }
                    lastReadBytes = readBytes;
                    lastWrittenBytes = writtenBytes;
                    lastTimeoutCheck = now;
                } else {
                    log.warn("timeoutAsync: negative time on session id: {}", wsSessionId);
                    conn.close(CloseCodes.GOING_AWAY, "Timeout expired");
                }
            } catch (IllegalStateException ise) {
                // covers the race where the session closes after the isClosed() guard above
                if (isDebug) {
                    log.debug("timeoutAsync: session closed mid-check, releasing ref", ise);
                }
                wsSession = null;
            } catch (Throwable t) {
                log.warn(sm.getString("wsHttpUpgradeHandler.timeoutAsyncFailed"), t);
            }
        }
    }

}

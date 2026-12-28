package org.red5.net.websocket.server;

import org.red5.net.websocket.WebSocketScope;
import org.red5.net.websocket.listener.IWebSocketDataListener;
import org.red5.server.api.scope.IScope;

/**
 * Stands in for the websocket scope of a room that does not exist yet, so an application can decide about a connection before its request
 * path creates anything. Its path is the requested one and its scope is the deepest scope that already exists on that path. It is never
 * registered with a manager and is not set on the scope; once the connection is admitted it is replaced by the room's own websocket scope,
 * which takes over the listeners added here.
 */
class PendingWebSocketScope extends WebSocketScope {

    /**
     * @param existing deepest scope that exists on the requested path
     * @param path requested path
     * @param appWsScope websocket scope of the application, whose listeners a new room receives, or null
     */
    PendingWebSocketScope(IScope existing, String path, WebSocketScope appWsScope) {
        // not setScope, which would replace the existing scope's own websocket scope attribute
        this.scope = existing;
        this.path = path;
        if (appWsScope != null) {
            for (IWebSocketDataListener listener : appWsScope.getListeners()) {
                listeners.add(listener);
            }
        }
    }

}

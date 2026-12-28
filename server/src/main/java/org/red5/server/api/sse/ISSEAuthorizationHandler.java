package org.red5.server.api.sse;

import org.red5.server.api.scope.IScope;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Lets an application decide who may use its Server-Sent Events endpoint. Implement it on the application's scope handler (the
 * <code>web.handler</code> bean). Without it every subscriber is accepted, unless the SSE servlet's <code>requireAuthorization</code>
 * init-param is true, in which case every request is refused.
 *
 * An exception thrown by either method refuses the request.
 *
 * @author Paul Gregoire
 */
public interface ISSEAuthorizationHandler {

    /**
     * Called before an event stream is opened.
     *
     * @param request the subscriber's request, with its headers, parameters, session and principal
     * @param scope application scope whose events the subscriber will receive
     * @return true to open the stream, false to refuse it with 403
     */
    boolean sseSubscribe(HttpServletRequest request, IScope scope);

    /**
     * Called before a posted event is delivered. Posts are only accepted when the SSE servlet's <code>allowPost</code> init-param is true.
     *
     * @param request the publisher's request; its body has already been read
     * @param scope scope the event is for, which is this application or a scope inside it
     * @param connectionId connection the event is for, or null when it is for every connection of the scope
     * @param event event name
     * @return true to deliver the event, false to refuse it with 403
     */
    boolean ssePublish(HttpServletRequest request, IScope scope, String connectionId, String event);

}

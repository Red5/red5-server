package org.red5.net.websocket.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.websocket.server.HandshakeRequest;

/**
 * Browser clients can not set headers on a WebSocket, so they send tokens as a query parameter or subprotocol. Neither may be logged.
 */
public class HandshakeLoggingTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(DefaultServerEndpointConfigurator.class);

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private Level level;

    @Before
    public void setUp() {
        level = logger.getLevel();
        logger.setLevel(Level.TRACE);
        appender.start();
        logger.addAppender(appender);
    }

    @After
    public void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(level);
    }

    @Test
    public void testRequestedSubprotocolsAreNotLogged() {
        assertEquals("chat", new DefaultServerEndpointConfigurator().getNegotiatedSubprotocol(List.of("chat"), List.of("bearer.hunter2", "chat")));
        assertNothingLeaked();
    }

    @Test
    public void testQueryStringIsNotLogged() {
        HandshakeRequest request = (HandshakeRequest) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { HandshakeRequest.class }, (proxy, method, args) -> "getRequestURI".equals(method.getName()) ? URI.create("ws://localhost:5080/chat/room?token=hunter2") : null);
        // no application scope is bound, so the request is reported in a warning
        new DefaultServerEndpointConfigurator().modifyHandshake(null, request, null);
        assertTrue("no warning was logged", appender.list.stream().anyMatch(e -> e.getLevel() == Level.WARN));
        assertNothingLeaked();
    }

    private void assertNothingLeaked() {
        assertFalse("nothing was logged", appender.list.isEmpty());
        assertEquals(List.of(), appender.list.stream().filter(e -> e.getFormattedMessage().contains("hunter2")).map(ILoggingEvent::getMessage).toList());
    }
}

/*
 * RED5 Open Source Media Server - https://github.com/Red5/ Copyright 2006-2023 by respective authors (see below). All rights reserved. Licensed under the Apache License, Version
 * 2.0 (the "License"); you may not use this file except in compliance with the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0 Unless
 * required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language governing permissions and limitations under the License.
 */

package org.red5.server.net.servlet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.red5.server.api.scope.IGlobalScope;
import org.red5.server.api.scope.IScope;
import org.red5.server.util.ScopeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * <p>ServletUtils class.</p>
 *
 * @author mondain
 */
public class ServletUtils {

    private static Logger log = LoggerFactory.getLogger(ServletUtils.class);

    /**
     * Default value is 2048.
     */
    public static final int DEFAULT_BUFFER_SIZE = 2048;

    /**
     * Copies information from the input stream to the output stream using a default buffer size of 2048 bytes.
     *
     * @param input
     *            input
     * @param output
     *            output
     * @throws java.io.IOException
     *             on error
     */
    public static void copy(InputStream input, OutputStream output) throws IOException {
        copy(input, output, DEFAULT_BUFFER_SIZE);
    }

    /**
     * Copies information from the input stream to the output stream using the specified buffer size
     *
     * @param input
     *            input
     * @param bufferSize
     *            buffer size
     * @param output
     *            output
     * @throws java.io.IOException
     *             on error
     */
    public static void copy(InputStream input, OutputStream output, int bufferSize) throws IOException {
        int availableBytes = input.available();
        log.debug("copy - bufferSize: {} available: {}", bufferSize, availableBytes);
        byte[] buf = null;
        if (availableBytes > 0) {
            if (availableBytes >= bufferSize) {
                buf = new byte[bufferSize];
            } else {
                buf = new byte[availableBytes];
            }
            int bytesRead = input.read(buf);
            while (bytesRead != -1) {
                output.write(buf, 0, bytesRead);
                bytesRead = input.read(buf);
                log.trace("Bytes read: {}", bytesRead);
            }
            output.flush();
        } else {
            log.debug("Available is 0, attempting to read anyway");
            buf = new byte[bufferSize];
            int bytesRead = input.read(buf);
            while (bytesRead != -1) {
                output.write(buf, 0, bytesRead);
                bytesRead = input.read(buf);
                log.trace("Bytes read: {}", bytesRead);
            }
            output.flush();
        }
    }

    /** Maximum request body accepted by the servlet helpers, configurable via the red5.servlet.maxRequestBody property. */
    public static final long MAX_REQUEST_BODY_SIZE = Long.getLong("red5.servlet.maxRequestBody", 4L * 1024 * 1024);

    /**
     * Copies information from the http request to the output stream, enforcing {@link #MAX_REQUEST_BODY_SIZE} as the content length limit.
     *
     * @param req
     *            Request
     * @param output
     *            Output stream
     * @throws java.io.IOException
     *             on error
     */
    public static void copy(HttpServletRequest req, OutputStream output) throws IOException {
        copy(req, output, MAX_REQUEST_BODY_SIZE);
    }

    /**
     * Copies the request body to the output stream using a fixed size buffer, enforcing <code>limit</code> on the
     * number of bytes actually read regardless of the declared Content-Length.
     *
     * @param req request
     * @param output output stream
     * @param limit maximum number of body bytes to accept
     * @throws IOException on I/O error or when the body exceeds the limit
     */
    public static void copy(HttpServletRequest req, OutputStream output, long limit) throws IOException {
        long declared = req.getContentLengthLong();
        log.debug("copy - declared length: {} limit: {}", declared, limit);
        if (declared > limit) {
            throw new IOException("Request body of " + declared + " bytes exceeds the limit of " + limit);
        }
        if (declared == 0) {
            log.debug("Nothing to available to copy");
            return;
        }
        InputStream input = req.getInputStream();
        // never size the buffer from the declared length; stream with a bounded buffer and count what is really read
        byte[] buf = new byte[8192];
        long total = 0;
        int bytesRead;
        while ((bytesRead = input.read(buf)) != -1) {
            total += bytesRead;
            if (total > limit) {
                throw new IOException("Request body exceeds the limit of " + limit + " bytes");
            }
            output.write(buf, 0, bytesRead);
            log.trace("Bytes read: {}", bytesRead);
        }
        output.flush();
    }

    /**
     * Copies information between specified streams and then closes both of the streams.
     *
     * @param output
     *            output
     * @param input
     *            input
     * @throws java.io.IOException
     *             on error
     */
    public static void copyThenClose(InputStream input, OutputStream output) throws IOException {
        copy(input, output);
        input.close();
        output.close();
    }

    /**
     * <p>getBytes.</p>
     *
     * @param input
     *            input stream
     * @return a byte[] containing the information contained in the specified InputStream.
     * @throws java.io.IOException
     *             on error
     */
    public static byte[] getBytes(InputStream input) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        copy(input, result);
        result.close();
        return result.toByteArray();
    }

    /**
     * Return all remote addresses that were involved in the passed request.
     *
     * @param request
     *            request
     * @return remote addresses
     */
    public static List<String> getRemoteAddresses(HttpServletRequest request) {
        List<String> addresses = new ArrayList<String>();
        addresses.add(request.getRemoteHost());
        if (!request.getRemoteAddr().equals(request.getRemoteHost())) {
            // Store both remote host and remote address
            addresses.add(request.getRemoteAddr());
        }
        final String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null) {
            // Also store address this request was forwarded for.
            final String[] parts = forwardedFor.split(",");
            for (String part : parts) {
                addresses.add(part);
            }
        }
        final String httpVia = request.getHeader("Via");
        if (httpVia != null) {
            // Also store address this request was forwarded for.
            final String[] parts = httpVia.split(",");
            for (String part : parts) {
                addresses.add(part);
            }
        }
        return Collections.unmodifiableList(addresses);
    }

    /**
     * Returns the application scope that belongs to a web application. This takes the servlet context instead of a request, because
     * {@link HttpServletRequest#getContextPath()} returns the path as the client wrote it: a request for
     * <code>/live/../chat/events</code> reaches the chat application, but its first path segment is live.
     *
     * @param context servlet context of the web application
     * @param globalScope global scope that holds the application
     * @return application scope, which is live for the root web application, or null if the application has none
     */
    public static IScope getApplicationScope(ServletContext context, IGlobalScope globalScope) {
        String path = context.getContextPath();
        String name = path == null || path.isEmpty() || "/".equals(path) ? "live" : path.split("/")[1];
        IScope scope = ScopeUtils.resolveScope(globalScope, name);
        if (scope == null || !ScopeUtils.isApp(scope)) {
            log.warn("No application scope '{}' for web application '{}'", name, path);
            return null;
        }
        return scope;
    }

}

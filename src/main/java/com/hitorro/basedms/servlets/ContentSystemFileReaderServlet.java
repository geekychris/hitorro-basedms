/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.servlets;

import com.hitorro.base.objects.Content;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.core.string.Fmt;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Read the content of a content object....only works on content.
 * <p/>
 * Access goes through the session's SecurityService: when the request carries a {@link DMSPrincipal} (request
 * attribute {@link #PrincipalAttribute}) the session runs with realm security as that principal, and a content the
 * principal may not read answers 404, with the same response as a content that does not exist. Without the attribute
 * the session is as the factory made it (security off unless the app turned it on), as before.
 */
public class ContentSystemFileReaderServlet extends HttpServlet {
    public static final String DownloadKey = "/download";
    /** Request attribute holding the {@link DMSPrincipal} of the caller, set by an authentication filter. */
    public static final String PrincipalAttribute = DMSPrincipal.class.getName();
    /**
     *
     */
    private static final long serialVersionUID = -6313282113050658932L;

    /**
     * A new session for a request. Override to change how sessions are made or how the principal is found.
     */
    protected DMSSession openSession(HttpServletRequest request) {
        DMSSession session = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSession();
        Object p = request.getAttribute(PrincipalAttribute);
        if (p instanceof DMSPrincipal principal) {
            session.setSecurityModel(DMSRealmSecurityModel.me);
            session.setPrincipal(principal);
        }
        return session;
    }

    /**
     * The bytes of a content the principal may read. Goes through the session's access check.
     */
    protected InputStream openStream(DMSSession session, Content content) throws Exception {
        return session.openContent(content);
    }

    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String t = request.getPathInfo();
        String guid;
        boolean downloadHeader = false;
        if (t == null) {
            response.sendError(404);
            return;
        }
        if (t.startsWith(DownloadKey)) {
            guid = t.substring(DownloadKey.length());
            downloadHeader = true;
        } else {
            guid = t;
        }
        if (guid == null || guid.isEmpty() || guid.charAt(0) != '/') {
            // can't find it
            response.sendError(404);
            return;
        }
        int index = guid.indexOf(".");
        if (index < 0) {
            index = guid.length();
        }
        guid = guid.substring(1, index);
        DMSSession session = null;
        try {
            session = openSession(request);
            Object o = session.getObjectFromGuid(guid);
            Content cont = null;
            // unknown, not a content and not readable all look the same
            if (!(o instanceof Content) || !session.canReadContent((Content) o)) {
                response.sendError(404);
                return;
            }
            cont = (Content) o;

            int buffsize = 1024 * 32;
            byte[] mybuff = new byte[buffsize];
            if (downloadHeader) {
                response.setHeader("Content-Disposition", Fmt.S("attachment; filename=\"%s\";", cont.getOriginalFileName()));
            }
            InputStream raw = openStream(session, cont);
            BufferedInputStream in = new BufferedInputStream(raw, buffsize);
            BufferedOutputStream out = new BufferedOutputStream(response.getOutputStream(), buffsize);
            int nread;
            while ((nread = in.read(mybuff, 0, buffsize)) != -1) {
                out.write(mybuff, 0, nread);
            }
            out.flush();
            in.close();

        } catch (Exception exc) {
            response.sendError(404, "internal error");
        } finally {
            if (session != null) {
                DMSSessionFactory.getFactory().rollbackClose(session);
            }
        }
    }
}

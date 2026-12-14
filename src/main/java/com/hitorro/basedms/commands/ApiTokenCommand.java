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
package com.hitorro.basedms.commands;

import com.hitorro.base.objects.ApiToken;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.commandandcontrol.Command;
import com.hitorro.util.commandandcontrol.CommandSession;
import com.hitorro.util.commandandcontrol.Response;
import com.hitorro.util.commandandcontrol.RestOperations;
import com.hitorro.util.commandandcontrol.ano.CommandArgument;
import com.hitorro.util.commandandcontrol.ano.CommandDef;
import com.hitorro.util.core.string.StringUtil;
import com.hitorro.util.json.keys.IntegerProperty;
import com.hitorro.util.json.keys.StringProperty;
import tools.jackson.databind.JsonNode;

import java.util.Date;

/**
 * Create, list and revoke the API tokens scripts use for the REST API. The raw token is printed once, when it is
 * created; only its hash is stored.
 * <pre>
 *   apitoken operation="create" name="alice" label="nightly import" days=90;
 *   apitoken operation="list" name="alice";
 *   apitoken operation="revoke" prefix="k3m9x2ab";
 * </pre>
 */
@CommandDef(command = "user.apitoken", description = "Create, list or revoke API tokens for a user")
public class ApiTokenCommand extends Command {
    @CommandArgument(required = true)
    private StringProperty Operation = new StringProperty("operation", "create|list|revoke", "list");
    @CommandArgument(required = false)
    private StringProperty UserName = new StringProperty("name", "user name", null);
    @CommandArgument(required = false)
    private StringProperty Label = new StringProperty("label", "what the token is for", null);
    @CommandArgument(required = false)
    private IntegerProperty Days = new IntegerProperty("days", "days until it expires; 0 for never", 0);
    @CommandArgument(required = false)
    private StringProperty Prefix = new StringProperty("prefix", "token id to revoke", null);

    public boolean execute(String rawValue, JsonNode args, Response response, CommandSession session, RestOperations operation) throws Exception {
        String op = Operation.apply(args);
        // an operator command: token lookups are for system sessions
        DMSSession sess = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            if ("revoke".equalsIgnoreCase(op)) {
                ApiToken t = ApiToken.findByPrefix(sess, Prefix.apply(args));
                if (t == null) {
                    this.writeSimpleError(response, "No such token");
                    return false;
                }
                t.revoke();
                sess.saveOrUpdate(t);
                sess.commit();
                this.writeSuccess(response, "Revoked token %s", t.getPrefix());
                return true;
            }
            String userName = UserName.apply(args);
            User u = StringUtil.nullOrEmptyString(userName) ? null : User.getUserForName(sess, userName);
            if (u == null) {
                this.writeSimpleError(response, "User not found");
                return false;
            }
            if ("create".equalsIgnoreCase(op)) {
                int days = Days.apply(args);
                Date expires = days > 0 ? new Date(System.currentTimeMillis() + days * 86_400_000L) : null;
                ApiToken.Created c = ApiToken.create(u, Label.apply(args), expires);
                sess.persist(c.token());
                sess.commit();
                // the only time the token is shown
                this.writeSuccess(response, "Token for %s (id %s), shown once: %s", u.getName(), c.token().getPrefix(), c.rawToken());
                return true;
            }
            if ("list".equalsIgnoreCase(op)) {
                StringBuilder b = new StringBuilder();
                for (ApiToken t : ApiToken.forUser(sess, u.getId())) {
                    b.append(String.format("%s  %s  expires=%s  revoked=%s%n", t.getPrefix(), t.getName(), t.getExpiresAt(), t.getRevokedAt()));
                }
                this.writeSuccess(response, "%s", b.length() == 0 ? "no tokens" : b.toString());
                return true;
            }
            this.writeSimpleError(response, "Operation must be create, list or revoke");
            return false;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(sess);
        }
    }
}

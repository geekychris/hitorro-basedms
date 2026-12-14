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

import com.hitorro.basedms.db.PasswordMigration;
import com.hitorro.util.commandandcontrol.Command;
import com.hitorro.util.commandandcontrol.CommandSession;
import com.hitorro.util.commandandcontrol.Response;
import com.hitorro.util.commandandcontrol.RestOperations;
import com.hitorro.util.commandandcontrol.ano.CommandDef;
import tools.jackson.databind.JsonNode;

/**
 * Run the plaintext password migration by hand (it also runs at startup): hashes legacy plaintext passwords into
 * passwordHash and keeps the plaintext column. The plaintext is erased only when
 * dms.security.erasePlaintextPasswords=true (that part cannot be undone).
 */
@CommandDef(command = "user.migratepasswords", description = "Hash legacy plaintext user passwords (erases the plaintext only if dms.security.erasePlaintextPasswords=true)")
public class MigratePasswordsCommand extends Command {
    public boolean execute(String rawValue, JsonNode args, Response response, CommandSession session, RestOperations operation) throws Exception {
        PasswordMigration m = new PasswordMigration();
        PasswordMigration.Result r = m.run();
        int erased = PasswordMigration.eraseRequested() ? m.erasePlaintext() : 0;
        if (r.clean()) {
            this.writeSuccess(response, "Password migration: %s examined, %s hashed, %s already hashed, %s plaintext erased",
                    r.examined(), r.hashed(), r.kept(), erased);
        } else {
            this.writeSimpleError(response, "Password migration: %s of %s rows failed (ids %s)", r.failed(), r.examined(), r.failedIds());
        }
        return true;
    }
}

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
package com.hitorro.base.objects;

import com.hitorro.base.typesystem.accessors.GuidAccessor;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.io.StoreException;
import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import com.hitorro.util.typesystem.VersionBaseType;
import com.hitorro.util.typesystem.annotation.TypeClassMetaInfo;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.List;

/**
 * An API token for scripts. Only the SHA-256 of the token is stored (never the token): a token carries 256 bits of
 * randomness, so a slow password hash is not needed, and the lookup is an exact match on an indexed unique column.
 * A token looks like {@code hdms_<8 character id>_<43 characters>}; the id (the prefix) is stored in clear so tokens
 * can be listed and revoked. The raw token exists once, when it is created.
 */
@Entity
@Table(name = "api_token", indexes = {
        @Index(name = "api_token_hash_idx", columnList = "tokenHash", unique = true),
        @Index(name = "api_token_user_idx", columnList = "userId")})
@TypeClassMetaInfo(shortTypeName = "ApiToken",
        isView = false,
        isPersisted = true,
        schemaVersion = ApiToken.SerializationVersion,
        softLinkField = "tokenHash",
        guidAccessor = GuidAccessor.class)
public class ApiToken extends VersionBaseType {
    public static final int SerializationVersion = 1;
    public static final String TokenPrefix = "hdms_";
    private static final String ByHash = "from com.hitorro.base.objects.ApiToken where tokenHash = :a";
    private static final String ByUser = "from com.hitorro.base.objects.ApiToken where userId = :a order by createdAt";
    private static final String ByPrefix = "from com.hitorro.base.objects.ApiToken where prefix = :a";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String IdAlphabet = "abcdefghijkmnpqrstuvwxyz23456789";

    @Column(name = "userId", nullable = false)
    private long userId;

    @Column(name = "name", length = 120)
    private String name;

    @Column(name = "tokenHash", length = 64, nullable = false)
    private String tokenHash;

    @Column(name = "prefix", length = 16, nullable = false)
    private String prefix;

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "createdAt")
    private Date createdAt;

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "expiresAt")
    private Date expiresAt;

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "revokedAt")
    private Date revokedAt;

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "lastUsedAt")
    private Date lastUsedAt;

    /**
     * A new token for a user, not yet saved. The raw token is in {@link Created#rawToken()}; show it once and drop it.
     *
     * @param expiresAt when it stops working; null for never
     */
    public static Created create(User user, String name, Date expiresAt) {
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            id.append(IdAlphabet.charAt(RANDOM.nextInt(IdAlphabet.length())));
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String raw = TokenPrefix + id + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        ApiToken t = new ApiToken();
        t.userId = user.getId();
        t.name = name;
        t.prefix = id.toString();
        t.tokenHash = hash(raw);
        t.createdAt = new Date();
        t.expiresAt = expiresAt;
        return new Created(t, raw);
    }

    public record Created(ApiToken token, String rawToken) {
    }

    /**
     * SHA-256 of a token, lower case hex.
     */
    public static String hash(String rawToken) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(64);
            for (byte x : d) {
                b.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean looksLikeToken(String bearer) {
        return bearer != null && bearer.startsWith(TokenPrefix);
    }

    /**
     * The stored token for a raw token, whether or not it is still valid; null if unknown. Bound parameter.
     *
     * <p>Any session may call this: knowing the raw token is the credential, and only the hash of the presented
     * token is compared, so the lookup cannot reveal anyone else's token. Authentication runs before the caller is
     * known (an anonymous or realm-filtered session would see no tokens at all), so the lookup is not realm-filtered.
     * Check {@link #isActive(Date)} and the owning user before trusting the result.
     */
    public static ApiToken findByRawToken(DMSSession session, String rawToken) {
        if (rawToken == null || rawToken.isEmpty()) {
            return null;
        }
        return first(session.createUnsecuredQuery(ByHash, ApiToken.class)
                .setParameter("a", hash(rawToken)).list());
    }

    /**
     * The tokens of a user, oldest first. Allowed for system sessions, administrators and the user themselves (the
     * principal's user name is the user with this id); anyone else gets a {@link SecurityException}. Tokens carry no
     * realm and a plain query on them is administrator-only, so this is the way a user lists their own.
     */
    public static List<ApiToken> forUser(DMSSession session, long userId) {
        if (!mayManage(session, userId)) {
            throw new SecurityException("only the owner, an administrator or a system session may list a user's tokens");
        }
        return new java.util.ArrayList<>(session.createUnsecuredQuery(
                        ByUser, ApiToken.class)
                .setParameter("a", userId).list());
    }

    /**
     * The token with this id (prefix), or null. Allowed for system sessions, administrators and the token's owner;
     * anyone else gets a {@link SecurityException} (also when the prefix is unknown, so it cannot be probed).
     */
    public static ApiToken findByPrefix(DMSSession session, String prefix) {
        ApiToken t = first(session.createUnsecuredQuery(ByPrefix, ApiToken.class)
                .setParameter("a", prefix).list());
        if (!(isSystemOrAdmin(session) || (t != null && mayManage(session, t.getUserId())))) {
            throw new SecurityException("only the owner, an administrator or a system session may look a token up by its id");
        }
        return t;
    }

    private static boolean isSystemOrAdmin(DMSSession session) {
        com.hitorro.basedms.security.DMSPrincipal p = session == null ? null : session.getPrincipal();
        return p != null && (p.isSystem() || (!p.isAnonymous() && p.isAdmin()));
    }

    /** System, an administrator, or the principal is the user with this id. */
    private static boolean mayManage(DMSSession session, long userId) {
        if (isSystemOrAdmin(session)) {
            return true;
        }
        com.hitorro.basedms.security.DMSPrincipal p = session == null ? null : session.getPrincipal();
        if (p == null || p.isAnonymous() || p.userName() == null) {
            return false;
        }
        User me = User.getUserForName(session, p.userName());
        return me != null && me.getId() != null && me.getId() == userId;
    }

    private static ApiToken first(List<ApiToken> l) {
        return l.isEmpty() ? null : l.get(0);
    }

    public boolean isActive(Date now) {
        return revokedAt == null && (expiresAt == null || expiresAt.after(now));
    }

    public long getUserId() {
        return userId;
    }

    public String getName() {
        return name;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getPrefix() {
        return prefix;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public Date getExpiresAt() {
        return expiresAt;
    }

    public Date getRevokedAt() {
        return revokedAt;
    }

    public void revoke() {
        if (revokedAt == null) {
            revokedAt = new Date();
        }
    }

    public Date getLastUsedAt() {
        return lastUsedAt;
    }

    public void setLastUsedAt(Date lastUsedAt) {
        this.lastUsedAt = lastUsedAt;
    }

    public int getSerializationVersion() {
        return SerializationVersion;
    }

    public void serialize(HTObjectOutputStream os) throws IOException, StoreException {
        os.writeInt(getSerializationVersion());
        super.serialize(os);
        os.writeLong(userId);
        os.writeString(name);
        os.writeString(tokenHash);
        os.writeString(prefix);
        os.writeDate(createdAt);
        os.writeDate(expiresAt);
        os.writeDate(revokedAt);
        os.writeDate(lastUsedAt);
    }

    public void deserialize(HTObjectInputStream os) throws IOException, ClassNotFoundException, StoreException {
        int version = os.readInt();
        super.deserialize(os);
        switch (version) {
            case 1:
                userId = os.readLong();
                name = os.readString();
                tokenHash = os.readString();
                prefix = os.readString();
                createdAt = os.readDate();
                expiresAt = os.readDate();
                revokedAt = os.readDate();
                lastUsedAt = os.readDate();
        }
    }
}

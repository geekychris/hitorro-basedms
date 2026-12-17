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
package com.hitorro.basedms.folder;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * The folder tree: paths, filing, links and listings. All of it runs in the caller's session and transaction, so the
 * caller commits (and a failure rolls everything back, including a rename half way through a big tree).
 *
 * <p>Model: a folder has a {@code parentFolder} (null for a cabinet) and a materialised {@code path}. The primary
 * location of an object is its {@code owningContainer}; the primary folder is also one of its {@code containers}, so
 * the older container queries keep finding it. Every other container is a link ("multi-filed"). Names are unique among
 * siblings, ignoring case: the unique index is on the hash of the lower-cased path.
 *
 * <p>Access: listings and lookups go through the session's access filter, so nothing below BROWSE is returned or
 * counted. Moving needs the CHANGE_LOCATION permit on the object and RELATE on the target folder, linking and
 * unlinking need RELATE on the folder, creating a folder needs RELATE on the parent, and a cabinet is created by an
 * administrator.
 */
public final class FolderService {
    /** A sibling of that name exists (visible to the caller or not); the HTTP layer answers 409. */
    public static class NameTakenException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public NameTakenException(String message) {
            super(message);
        }
    }

    /** Rows updated, or folders loaded, per statement and per memory chunk. */
    public static final int BatchSize = 1000;
    /** A rename or move of a bigger tree is refused unless a system session runs it. */
    public static final int MaxSubtreeForUsers = 200_000;

    /** Test hook: called after each chunk of a subtree rewrite with the number of folders done so far. */
    static volatile IntConsumer rewriteObserver = null;

    private FolderService() {
    }

    // ---- names and paths

    /** A path as {@code /a/b/c}: leading slash, no empty or dot segments. */
    public static String normalize(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("a path is required");
        }
        List<String> parts = segments(path);
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("the path names no folder");
        }
        return "/" + String.join("/", parts);
    }

    static List<String> segments(String path) {
        List<String> parts = new ArrayList<>();
        for (String p : path.split("/")) {
            if (p.isEmpty()) {
                continue;
            }
            checkName(p);
            parts.add(p);
        }
        return parts;
    }

    public static void checkName(String name) {
        if (name == null || name.isBlank() || !name.equals(name.strip())) {
            throw new IllegalArgumentException("a folder name is not empty and has no leading or trailing blanks");
        }
        if (name.length() > Folder.MaxNameLength) {
            throw new IllegalArgumentException("a folder name has at most " + Folder.MaxNameLength + " characters");
        }
        if (name.contains("/") || name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException("a folder name has no '/' and is not '.' or '..': " + name);
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) {
                throw new IllegalArgumentException("a folder name has no control characters");
            }
        }
    }

    static String childPath(String parentPath, String name) {
        String p = (parentPath == null ? "" : parentPath) + "/" + name;
        if (p.length() > Folder.MaxPathLength) {
            throw new IllegalArgumentException("the path is longer than " + Folder.MaxPathLength + " characters");
        }
        return p;
    }

    /** The unique key of a path: SHA-256 of the lower-cased path, hex. */
    public static String hash(String path) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(path.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- lookup

    /** The live folder at a path (case-insensitive), or null when there is none or the principal cannot see it. */
    public static Folder resolvePath(DMSSession s, String path) {
        String p = normalize(path);
        List<Folder> l = s.createQuery("from Folder f where f.pathHash = :h and f.nextVersion is null", Folder.class)
                .setParameter("h", hash(p)).list();
        return l.isEmpty() ? null : l.get(0);
    }

    /** Whether any live folder (visible or not) holds the path. */
    private static boolean exists(DMSSession s, String path) {
        Long n = s.createUnsecuredQuery("select count(f) from Folder f where f.pathHash = :h", Long.class)
                .setParameter("h", hash(path)).uniqueResult();
        return n != null && n > 0;
    }

    /** Creates the folders of a path that are missing and returns the last one. Existing ones are reused. */
    public static Folder mkdirs(DMSSession s, String path) {
        return mkdirs(s, path, false);
    }

    /**
     * {@link #mkdirs(DMSSession, String)}, optionally letting a non-administrator create the first segment as a cabinet.
     * That is the 4.3.0 behaviour of {@code BaseUtil.getLeafFolder}, which import and post code relies on; the REST
     * API and new code use the strict form.
     */
    public static Folder mkdirs(DMSSession s, String path, boolean anyoneMakesCabinets) {
        Folder current = null;
        String sofar = "";
        for (String name : segments(normalize(path))) {
            sofar = sofar + "/" + name;
            Folder found = resolvePath(s, sofar);
            if (found == null) {
                if (exists(s, sofar)) {
                    // the same answer as a visible name clash, so a caller cannot probe for folders it may not browse
                    throw new NameTakenException("the name " + name + " is not available in " + (current == null ? "/" : current.getPath()));
                }
                found = createFolder(s, current, name, anyoneMakesCabinets);
            }
            current = found;
        }
        return current;
    }

    /** A new folder in a parent (null: a cabinet, administrators only). */
    public static Folder createFolder(DMSSession s, Folder parent, String name) {
        return createFolder(s, parent, name, false);
    }

    private static Folder createFolder(DMSSession s, Folder parent, String name, boolean anyoneMakesCabinets) {
        checkName(name);
        if (parent == null) {
            if (!anyoneMakesCabinets && s.isSecurityOn() && !s.getPrincipal().isAdmin()) {
                throw new AccessDeniedException("only administrators create cabinets");
            }
        } else {
            s.requireLevel(parent, AclLevel.RELATE);
        }
        String path = childPath(parent == null ? null : parent.getPath(), name);
        if (exists(s, path)) {
            throw new NameTakenException("the name " + name + " is not available in " + (parent == null ? "/" : parent.getPath()));
        }
        Folder f = new Folder();
        f.initIdentityIfMissing();
        f.setName(name);
        f.setPath(path);
        f.setPathHash(hash(path));
        f.setIsRootLevel(parent == null);
        if (parent != null) {
            f.setParentFolder(parent);
            f.addContainer(parent);
        }
        s.persist(f);   // takes the ACL of the parent (nearest ancestor with one), see AclService.inheritFor
        return f;
    }

    /**
     * Persists {@code next}, a new version of {@code old} (made with createMinorVersion and the like), and hands it the
     * live path: the old row's hash is cleared and written before the new row takes it, so the unique index never
     * sees two live rows.
     */
    public static void supersede(DMSSession s, Folder old, Folder next) {
        String path = old.getPath();
        old.setPathHash(null);
        next.setPathHash(null);
        s.persist(next);
        s.flushSupport();
        next.setPath(path);
        next.setPathHash(hash(path));
    }

    // ---- filing

    /** Whether the folder is a primary or a link location of the object. */
    private static boolean isIn(VersionableObject o, Folder f) {
        if (o.getOwningContainer() != null && sameId(o.getOwningContainer(), f)) {
            return true;
        }
        return o.getContainers().stream().anyMatch(c -> sameId(c, f));
    }

    private static boolean sameId(Container a, Container b) {
        return a == b || (a.getId() != null && a.getId().equals(b.getId()));
    }

    private static void removeContainerLink(VersionableObject o, Container c) {
        o.getContainers().removeIf(x -> sameId(x, c));
    }

    /**
     * Moves an object out of {@code from} into {@code to}. If {@code from} is the primary folder, the primary folder
     * becomes {@code to} and the other links stay; if {@code from} is a link, that link moves. A folder is moved as a
     * subtree (every descendant path is rewritten), refusing a move under itself and a name that is taken at the target.
     */
    public static void move(DMSSession s, VersionableObject o, Folder from, Folder to) {
        if (o instanceof Folder folder) {
            moveFolder(s, folder, to);
            return;
        }
        if (to == null) {
            throw new IllegalArgumentException("a target folder is required");
        }
        requireMovable(s, o, to);
        if (from == null || !isIn(o, from)) {
            throw new IllegalArgumentException("the object is not in the folder it is moved from");
        }
        boolean primary = o.getOwningContainer() != null && sameId(o.getOwningContainer(), from);
        removeContainerLink(o, from);
        if (!isIn(o, to)) {
            o.addContainer(to);
        }
        if (primary) {
            o.setOwningContainer(to);
        } else if (o.getOwningContainer() != null && sameId(o.getOwningContainer(), to)) {
            // moving a link onto the primary folder: nothing to add
            removeContainerLink(o, to);
            o.addContainer(to);
        }
        s.searchDirty(o.getGuid());
        AuditService.record(s, AuditEvent.Move, o, Map.of("from", String.valueOf(from.getPath()), "to", String.valueOf(to.getPath())));
    }

    private static void requireMovable(DMSSession s, VersionableObject o, Folder to) {
        if (s.isSecurityOn() && !s.hasPermit(o, ExtendedPermit.CHANGE_LOCATION)) {
            throw new AccessDeniedException("change location is required to move an object");
        }
        if (to != null) {
            s.requireLevel(to, AclLevel.RELATE);
        }
    }

    /** Adds a link: the object is also filed in the folder. Needs RELATE on the folder and BROWSE on the object. */
    public static void link(DMSSession s, VersionableObject o, Folder folder) {
        if (o instanceof Folder) {
            throw new IllegalArgumentException("a folder has one parent and cannot be linked");
        }
        s.requireLevel(folder, AclLevel.RELATE);
        s.requireLevel(o, AclLevel.BROWSE);
        if (isIn(o, folder)) {
            return;
        }
        o.addContainer(folder);
        s.searchDirty(o.getGuid());
        AuditService.record(s, AuditEvent.Link, o, Map.of("folder", String.valueOf(folder.getPath())));
    }

    /** Removes a link. The primary folder cannot be unlinked: move the object instead. */
    public static void unlink(DMSSession s, VersionableObject o, Folder folder) {
        s.requireLevel(folder, AclLevel.RELATE);
        if (o.getOwningContainer() != null && sameId(o.getOwningContainer(), folder)) {
            throw new IllegalArgumentException("the primary folder cannot be unlinked, move the object to another folder");
        }
        if (o.getContainers().stream().noneMatch(c -> sameId(c, folder))) {
            return;
        }
        removeContainerLink(o, folder);
        s.searchDirty(o.getGuid());
        AuditService.record(s, AuditEvent.Unlink, o, Map.of("folder", String.valueOf(folder.getPath())));
    }

    /** The folders an object is filed in: the primary one first, then the links. */
    public static List<Container> locations(VersionableObject o) {
        List<Container> l = new ArrayList<>();
        if (o.getOwningContainer() != null) {
            l.add(o.getOwningContainer());
        }
        for (Container c : o.getContainers()) {
            if (l.stream().noneMatch(x -> sameId(x, c))) {
                l.add(c);
            }
        }
        return l;
    }

    // ---- listing

    /**
     * The children of a folder, subfolders first (by name) and then the other objects (newest first), one page of
     * {@code size}. Only what the principal may browse is returned and counted. Pages start at 0.
     */
    public static Page<VersionableObject> listChildren(DMSSession s, Folder folder, int page, int size) {
        if (page < 0 || size < 1 || size > 1000) {
            throw new IllegalArgumentException("page is 0 or more and size 1 to 1000");
        }
        s.requireLevel(folder, AclLevel.BROWSE);
        long folders = s.createQuery("select count(f) from Folder f where f.parentFolder.id = :id and f.nextVersion is null", Long.class)
                .setParameter("id", folder.getId()).uniqueResult();
        long others = s.createQuery(OtherCount, Long.class).setParameter("id", folder.getId()).uniqueResult();
        long offset = (long) page * size;
        List<VersionableObject> items = new ArrayList<>();
        if (offset < folders) {
            items.addAll(s.createQuery("from Folder f where f.parentFolder.id = :id and f.nextVersion is null order by lower(f.name), f.id", Folder.class)
                    .setParameter("id", folder.getId()).setFirstResult((int) offset).setMaxResults(size).list());
        }
        int room = size - items.size();
        if (room > 0) {
            long objectOffset = Math.max(0, offset - folders);
            // ids first, from versionable_object alone (no join of every subclass table: Postgres would plan the
            // 14-way join above jit_above_cost and JIT-compile it), then the page's entities by id
            List<Long> ids = s.createQuery(OtherIds, Long.class).setParameter("id", folder.getId())
                    .setFirstResult((int) objectOffset).setMaxResults(room).list();
            if (!ids.isEmpty()) {
                Map<Long, VersionableObject> byId = new HashMap<>();
                // documents are the common case: load them as Document (versionable_object + document + post only)
                for (VersionableObject o : s.createQuery("from Document d where d.id in :ids", Document.class)
                        .setParameter("ids", ids).list()) {
                    byId.put(o.getId(), o);
                }
                // anything else (user, workflow item, ...) is rare in a folder: one polymorphic load by primary key
                List<Long> rest = new ArrayList<>(ids);
                rest.removeAll(byId.keySet());
                if (!rest.isEmpty()) {
                    for (VersionableObject o : s.createQuery("from VersionableObject v where v.id in :ids", VersionableObject.class)
                            .setParameter("ids", rest).list()) {
                        byId.put(o.getId(), o);
                    }
                }
                for (Long oid : ids) {
                    VersionableObject o = byId.get(oid);
                    if (o != null) {
                        items.add(o);
                    }
                }
            }
        }
        return new Page<>(items, folders + others, page, size);
    }

    private static final String OtherWhere = "v.nextVersion is null and not exists (select 1 from Folder fo where fo.id = v.id) and "
            + "(v.owningContainer.id = :id or exists (select 1 from v.containers c where c.id = :id))";
    private static final String OtherCount = "select count(v) from VersionableObject v where " + OtherWhere;
    private static final String OtherIds = "select v.id from VersionableObject v where " + OtherWhere + " order by v.creationDate desc, v.id desc";

    // ---- rename and move of folders

    /** Renames a folder; every descendant path follows, in this transaction. Needs WRITE on the folder. */
    public static void rename(DMSSession s, Folder folder, String newName) {
        checkName(newName);
        s.requireLevel(folder, AclLevel.WRITE);
        if (folder.getName().equals(newName)) {
            return;
        }
        String oldPath = folder.getPath();
        repath(s, folder, folder.getParentFolder(), newName);
        s.searchDirtySubtree(folder.getGuid());
        AuditService.record(s, AuditEvent.Rename, folder, Map.of("from", oldPath, "to", folder.getPath()));
    }

    /** Moves a folder (with everything below it) under another folder; null makes it a cabinet (administrators). */
    public static void moveFolder(DMSSession s, Folder folder, Folder to) {
        requireMovable(s, folder, to);
        if (to == null && s.isSecurityOn() && !s.getPrincipal().isAdmin()) {
            throw new AccessDeniedException("only administrators make cabinets");
        }
        if (to != null && (sameId(to, folder) || to.getPath().toLowerCase(Locale.ROOT).startsWith(folder.getPath().toLowerCase(Locale.ROOT) + "/"))) {
            throw new IllegalArgumentException("a folder cannot be moved into itself or below itself");
        }
        String oldPath = folder.getPath();
        repath(s, folder, to, folder.getName());
        s.searchDirtySubtree(folder.getGuid());
        AuditService.record(s, AuditEvent.Move, folder, Map.of("from", oldPath, "to", folder.getPath()));
    }

    private static void repath(DMSSession s, Folder folder, Folder newParent, String newName) {
        String newPath = childPath(newParent == null ? null : newParent.getPath(), newName);
        String oldPath = folder.getPath();
        boolean sameKey = hash(newPath).equals(folder.getPathHash());
        if (!sameKey && exists(s, newPath)) {
            throw new NameTakenException("the name " + newName + " is not available in " + (newParent == null ? "/" : newParent.getPath()));
        }
        // the subtree first, so a failure leaves the folder row itself unchanged too
        Long total = s.createUnsecuredQuery("select count(f) from Folder f where f.path like :p escape :esc", Long.class)
                .setParameter("p", escapeLike(oldPath) + "/%").setParameter("esc", '!').uniqueResult();
        if (total != null && total > MaxSubtreeForUsers && s.isSecurityOn() && !s.getPrincipal().isSystem()) {
            throw new IllegalArgumentException("that folder has " + total + " subfolders, ask an administrator to do it");
        }
        Long id = folder.getId();
        Map<Long, String> level = new HashMap<>();
        level.put(id, newPath);
        // the folder itself
        updateRow(s, id, folder.getName().equals(newName) ? null : newName, newPath);
        int done = 1;
        while (!level.isEmpty()) {
            Map<Long, String> next = new HashMap<>();
            List<Long> ids = new ArrayList<>(level.keySet());
            for (int from = 0; from < ids.size(); from += BatchSize) {
                List<Long> chunk = ids.subList(from, Math.min(ids.size(), from + BatchSize));
                List<Object[]> children = s.createUnsecuredQuery(
                        "select f.id, f.name, f.parentFolder.id from Folder f where f.parentFolder.id in :ids and f.nextVersion is null order by f.id",
                        Object[].class).setParameter("ids", chunk).list();
                for (Object[] c : children) {
                    String p = childPath(level.get((Long) c[2]), (String) c[1]);
                    next.put((Long) c[0], p);
                    updateRow(s, (Long) c[0], null, p);
                    done++;
                    if (done % BatchSize == 0) {
                        IntConsumer obs = rewriteObserver;
                        if (obs != null) {
                            obs.accept(done);
                        }
                    }
                }
            }
            level = next;
        }
        IntConsumer obs = rewriteObserver;
        if (obs != null) {
            obs.accept(done);
        }
        // now the entity itself, so the session and the rows agree
        if (!folder.getName().equals(newName)) {
            folder.setName(newName);
        }
        folder.setPath(newPath);
        folder.setPathHash(hash(newPath));
        folder.setIsRootLevel(newParent == null);
        if (newParent != (Object) folder.getParentFolder() && (newParent == null || folder.getParentFolder() == null
                || !sameId(newParent, folder.getParentFolder()))) {
            Folder oldParent = folder.getParentFolder();
            if (oldParent != null) {
                removeContainerLink(folder, oldParent);
            }
            folder.setParentFolder(newParent);
            if (newParent != null) {
                folder.addContainer(newParent);
            }
        }
        s.flushSupport();
    }

    private static void updateRow(DMSSession s, Long id, String name, String path) {
        var q = s.createUnsecuredQuery(name == null
                ? "update Folder f set f.path = :p, f.pathHash = :h where f.id = :id"
                : "update Folder f set f.path = :p, f.pathHash = :h, f.name = :n where f.id = :id");
        q.setParameter("p", path).setParameter("h", hash(path)).setParameter("id", id);
        if (name != null) {
            q.setParameter("n", name);
        }
        q.executeUpdate();
    }

    private static String escapeLike(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}

# ADR 0004: Virtual documents, assemblies, lifecycles

Status: proposed (HITORRO-77, DMS phase 4; builds on ADR 0002 and ADR 0003)

## Context

A document could not be made of other documents. `Reference` is an unordered GUID-to-GUID link without a version
binding, `Container` is a query. A release of a multi-part document (a book of chapters of sections) could not be
reproduced once the parts moved on, and the lifecycle of a document was an int `state` that nothing used. Phase 4 adds
Documentum-style virtual documents, assemblies (snapshots), and lifecycles that move labels and ACLs.

## Decision

1. **Containment.** `Containment` rows hang off a parent *version*: the child's canonical GUID (the chronicle id), a
   gapped `orderNo` (1000, 2000, ...; unique per parent), and a binding: `boundVersion` (early), `bindingLabel` (late, a
   label of the child's tree) or neither (late: the assembly label, else CURRENT). It is a support entity, not a DMS
   type. Only fixed children: a query-backed child would have no stable order or version and would break assemblies.
   "Exactly one of label and version" is checked in `ContainmentService` (a CHECK constraint is not portable to H2,
   PostgreSQL and MySQL alike) and the `Binding` type cannot say both.
2. **`nodeKey` (addition to the ticket).** Every row has a UUID that is copied unchanged when the row is copied to a
   new parent version. Copying makes new row ids, so a diff keyed on containment id would call every node removed and
   added; `nodeKey` is the lineage id that makes `diff` exact.
3. **Editing structure.** VERSION on the parent (WRITE when the caller holds the check-out, `ObjectLockedException` for
   somebody else's check-out), RELATE on the head of the child's tree (the `AclLevel` doc says RELATE is "contain"), and
   the parent must be the head of its line, so earlier versions keep their structure. Order numbers: end = last + 1000,
   in between = the midpoint; when no gap is left the siblings are renumbered in steps of 1000 (two passes, the unique
   index is never violated). `copyBehavior` (reference|copy) is stored and copied with the row; nothing acts on it until
   a copy-document feature exists.
4. **Copy on version.** The ticket says to hook `createMajorMinorVersion`. That method has no session and the new
   version has no id yet, so the rows are copied in `DMSSession.persistVersionable` when a new version is persisted. It
   is the one place all of `createMajorVersion`, `createMinorVersion`, `createBranchVersion` and check-in (MAJOR, MINOR)
   pass. A SAME check-in makes no version and copies nothing. If a tree's root version is deleted, rows and assembly
   nodes are re-keyed to the new root's GUID (`VersionableObject.unlinkAux`).
5. **Cycles.** Rejected on `addChild` and `rebind`: depth first from the child's tree, following for every row the
   CURRENT version of its child tree *and* its explicit (bound or labelled) version when that is another one, so a loop
   through an old version is found. The exception names only GUIDs the caller may browse. A cycle written around the
   service (straight into the table, or by two concurrent transactions each adding half of A-B) cannot be prevented
   without a lock on the whole tree; it is made harmless instead: resolution keeps the set of ancestors and marks a
   repeat `UNRESOLVED: cycle`.
6. **Resolution.** `StructureResolver.resolve(session, root, assemblyLabel, maxDepth)`. A row's version is
   `boundVersion`, else `bindingLabel`, else the label in force (the assembly label, or the label a parent passes down
   with `useNodeLabel`), else CURRENT. **Flagged for the reviewer:** this follows ticket B.1 literally, so an explicit
   binding beats the assembly label. Documentum's "use APPROVED everywhere" would put the assembly label first. The
   precedence is one method (`Walk.node`) and a test (`precedenceIsBoundVersionThen...`). An unresolvable label marks
   the node `UNRESOLVED` with a reason (no title in it) and the walk goes on. Depth: default 10, hard cap 20, so the
   materialised path (up to 11 characters a level) fits `varchar(255)` and the unique index on MySQL. It reads one level
   at a time: one query for the rows of a level, one for the labels (statistics test: 200 nodes in a few queries).
7. **Access in a resolved tree.** The walk reads with the access filter off (a hidden node must still hold its place in
   the order) and then judges each node by the caller's level: below BROWSE the node is `HIDDEN` and carries only its
   path, order number, containment id and lineage key (no GUID, no title, no node name, no version, no children); BROWSE
   gives metadata and `contentAvailable=false`; READ and above `contentAvailable=true`. An unresolved node in a tree the
   caller cannot browse is shown as hidden, never as unresolved, so error text cannot confirm that the tree exists. The
   same rule applies in `AssemblyService.get`, `diff`, the delete guard (counts, not names), lifecycle predicate
   messages and the REST DTOs (a hidden node DTO has no title fields at all).
8. **Assemblies.** `Assembly` is a `VersionableObject` (ACL, owner, labels, audit, folder). `snapshot` resolves with
   cap depth and stores every node (`AssemblyNode`, path `/1000/2000`) in the transaction of the session; it needs READ
   on the root and BROWSE on every node (otherwise `AssemblyIncompleteException` with a count) and refuses unresolved
   nodes unless told otherwise. `AssemblyNode.containmentId` is a plain column, not a foreign key: a hard FK would block
   `removeChild` on a version an old assembly was taken from; an assembly must not depend on the live structure.
   A frozen assembly cannot get a new version and cannot be deleted until `unfreeze` (DELETE level, audited).
9. **Delete guard.** `VersionableObject.unlinkAux` (called from `DMSSession.delete`, its only caller) first calls
   `AssemblyService.requireNotReferenced`, before any label or link is touched, so a refused delete changes nothing. It
   refuses a version that is the root or a resolved version of an assembly (frozen or not: the foreign key would fail
   anyway) or the `boundVersion` of a containment row, with `VersionReferencedException` listing the assembly names and
   parent GUIDs the caller may browse and a count of the rest. The `BeforeDelete` trigger is not used: it has no
   session and its `execute` only handles `BeforePersist`. The rows of the version being deleted go with it.
10. **Diff.** Nodes are matched on `nodeKey`. `added`/`removed`: the key is in one assembly only. `moved`: another parent
    key or order number among the siblings. `changed`: another resolved version or another child tree. A node that moved
    and changed is in both lists; a chapter that got a new version is `changed`, as are its parents. Hidden nodes are opaque.
11. **Render.** At request time (needs READ on the assembly and on every node; below that the request fails with a count,
    nothing is dropped silently) the PDF of each node is chosen: the primary content if it is a PDF, else its `pdf`
    rendition (requested if missing). The ordered list (content id, title, depth) is the job argument, so the job
    (`AssemblyPdfTransformer`, PDFBox 3.0.3, already on the classpath through hitorro-base, now declared) runs with a
    fixed, already authorised list. The assembly gets a small primary content (`manifest.json`, the resolved tree)
    because renditions are children of a primary content; the PDF is a `pdf` rendition of it, so reading it follows
    the existing rule. The job waits (a minute, no attempt counted) while a part's rendition is pending and fails for good
    naming the node when one failed. The outline has one item per node, the root included, nested by depth; a node with no
    content of its own points at its first descendant's page. **Residual disclosure, for the reviewer:** anyone with READ
    on the assembly can read its PDF, also without READ on a chapter. The requester needed READ on all of them when the PDF
    was made; the ACL of the assembly is the grant.
12. **Lifecycles.** `Lifecycle` and `LifecycleState` (order, entry label, ACL on entry, `allowedNext`, entry predicate)
    are support entities; `VersionableObject` gets nullable `lifecycle` and `lifecycleState`. `promote`/`demote` need the
    EXECUTE_LIFECYCLE permit (a WRITE or VERSION holder without it is refused; the permit holder needs neither VERSION nor
    CHANGE_PERMISSION: label and ACL are set through internal paths, audited). The legal moves are a graph of
    `com.hitorro.util.statemachine.State` and `DirectedEdge` built from the persisted states. **Deviation:**
    `MooreStateMachine` itself is not used, its constructor needs the global `HTProperties` to be initialised, which a
    library must not require. The entry predicate is a `HTPredicate<PredicateContext>` looked up by name
    (`LifecyclePredicates.register` is the plug-in point); built in: `children-labelled:LABEL`. It is checked on promotion
    only. Demotion removes the label the left state set (otherwise a demoted Draft would still pass for Approved). A new
    version keeps the lifecycle and starts in its first state without the APPROVED label. The ready-made lifecycle
    `Document Approval` (Draft, Review, Approved sets APPROVED, Published) is seeded idempotently. New objects are not
    attached automatically.
13. **Schema.** No migration class. Every new column on `versionable_object` is nullable and every table is new, so
    `hbm2ddl update` creates them as it did for phases 2 and 3; `Phase4SchemaTest` takes a database to the phase 3
    shape and proves the upgrade on H2, PostgreSQL and MySQL. The only start-up data step is the lifecycle seed.
14. **Release.** hitorro-basedms 4.5.0 (additive API, nullable columns). hitorro-spring-boot moves to 4.5.0 and cannot
    merge before 4.5.0 is published. Rolling back: revert; the extra tables and nullable columns can stay.

## Alternatives considered

- *Query-backed children (like `Container`).* No stable order or version; breaks snapshots. Not done.
- *A foreign key from `AssemblyNode` to `Containment`.* Blocks structure edits on versions an old assembly came from.
- *A CHECK constraint for "label xor version".* Not available alike on H2, PostgreSQL and MySQL (the service enforces it).
- *An ACL row per assembly node.* An assembly is one object with one ACL; per-node access is the access of the version the
  node names, judged at read time.
- *A second state machine.* The state machine library of hitorro-util covers the transition graph.
- *Merging PDFs with LibreOffice or an external binary.* A pure library (PDFBox) needs no program installed and runs on the
  test machines.
- *Taking the label from the assembly before explicit bindings (Documentum "use APPROVED everywhere").* Not done, see 6.

## Consequences

Deleting a version can now fail for a reason that has nothing to do with the version's own tree; callers that catch
exceptions around `DMSSession.delete` see `VersionReferencedException` (409 in the REST API). A parent with many versions
keeps one set of rows per version (copy on version), which is what keeps old structures intact. Concurrent cross-
transaction cycle prevention is not provided (see 5).

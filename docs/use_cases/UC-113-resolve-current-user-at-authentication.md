# Use Case: Resolve the Current User at Authentication

## Overview

**Use Case ID:** UC-113
**Use Case Name:** Resolve the Current User at Authentication
**Primary Actor:** User (any authenticated request that creates or changes data)
**Secondary Actors:** API client (UC-078), Scheduler and system tasks (`@RunAs`), Developer (Quarkus 4 / Hibernate ORM 8 upgrade)
**Goal:** Every created or changed record still says who made the change, but the system finds out who that is once per request, while it authenticates, instead of asking the database again for every row it writes. Writing a record then needs no database access to fill in its author, which is what Hibernate ORM 8 requires of entity lifecycle callbacks.
**Status:** Draft — deferred on 2026-12-21, see [Why this is deferred](#why-this-is-deferred)

## Traceability

**Maps to:** NFR-033
**Implementation plan:** [docs/plans/current-user-id-on-identity.md](../plans/current-user-id-on-identity.md)
**Related:** UC-109 / NFR-030 (BR-109-1 and BR-109-3: the identity lookup runs under the `SQLITE_BUSY` retry boundary, and the new lookup joins it); UC-001 (auto-provisioning on first login: the one case where the account does not exist yet when the request is authenticated); UC-078 (API-key authentication: the provider has already loaded the user); UC-031 / UC-096 (bookmark import: the largest bulk write); NFR-004 (Envers auditing: unaffected, see BR-113-8); C-005 (the email address is the principal)

---

## Background

### What happens today

Most entities extend `AbstractEntity`, whose `AbstractEntityListener` fills `userErstellt` and `userMutiert` in `@PrePersist` and `@PreUpdate`. For each row it calls `CurrentUserService.currentUserID()`, which looks the account up by email: `UserRepo.findBenutzerIdFromBenutzername`, annotated `@Transactional(REQUIRES_NEW)`. The comment on that method records why it runs in a new transaction: run inside the caller's transaction, it produced stack overflows.

That means one lookup query, in its own transaction, for **every row written**. A bookmark import persists one row per folder, per bookmark and per property value (`BookmarkImportService`), so importing 1,000 bookmarks runs about 2,000 such lookups (measured on 2026-11-30). Each one opens a second pooled connection while the request's own transaction still holds its connection: a suspended transaction keeps its connection. Outside the listener, 25 call sites resolve the id the same way (`currentUserID()`, `currentUser()`, `currentUserRef()`), each with its own query.

### What Hibernate ORM 8 changes

Hibernate's 8.0 migration guide: "It has always been illegal to call the Hibernate session from an `Interceptor` or JPA entity lifecycle callback". 8.0 enforces this. Hibernate throws `IllegalStateException: Session method called from entity lifecycle callback or Interceptor method` (`AbstractSharedSessionContract.checkSessionReentrancy`), and no setting turns the check off. Quarkus 4.0.1 ships Hibernate ORM 8.0.0.CR2.

In the Quarkus 4 trial on 2026-11-30, 353 tests failed on this check. At that time the listener called `currentUserRef()`, and every stack trace led from there to `getReference` on the session that was flushing.

### What the trial showed (2026-11-30)

The 4.0 blocker on its own is a one-line fix, and the listener now contains it. With the listener calling `currentUserID()` instead of `currentUserRef()`, the full suite on Quarkus 4.0.1 showed **zero** reentrancy errors. Hibernate tracks the prohibition per session (`sessionUseProhibitedDepth` is an instance field), and the `REQUIRES_NEW` lookup runs in a new transaction and therefore in a new session, so Hibernate allows it.

That one line keeps everything else described above: a database round trip and a second connection for each written row, inside the writer's transaction. This use case removes them by resolving the id once, when the request is authenticated, and carrying it on the security identity.

### Why this is deferred

The remaining lookups are legal under Hibernate ORM 8, and they cost little. Measured on 2026-11-30 on Quarkus 3.40 with SQLite in WAL mode, for an import of 1,000 bookmarks (median of 20 runs each):

| | One lookup per row (today) | One lookup per request |
| --- | --- | --- |
| Time | 148 ms | 124 ms |
| Sessions, connections and transactions | 2,012 | 2 |
| SQL statements | 6,048 | 4,038 |

A lookup takes about 13 µs, and a normal save writes one or two rows. The second column was measured with a request-scoped cache of the id in `CurrentUserServiceImpl` (about 10 lines), not with the design below. The cache gets the same gain for much less code, so it is the first thing to try if this is picked up again.

Reasons to pick it up: large imports feel slow, or the extra connections show up as contention with many concurrent writers. The benchmark did not cover concurrent writers.

## Preconditions

- The request is authenticated: session cookie (form login), API key, or OIDC.
- The principal name is the account's email address (C-005).

## Main Success Scenario

1. User sends an authenticated request.
2. System authenticates the request and looks up the account that belongs to the principal.
3. System attaches the account's id to the request's security identity, together with the principal it was looked up for.
4. The request creates or changes one or more records.
5. For each record, System sets the timestamps and sets the creator and modifier from the id on the identity, without reading from the database.
6. System commits. Each record names the account that made the change, exactly as before.

## Alternative Flows

### A1: System Identity

**Trigger:** The identity has the `SYSTEM_ADMIN` role: a task running under `@RunAs`, or a system administrator (steps 2–5).
**Flow:**

1. System uses the fixed system-administrator id. It does not look anything up.
2. Use case continues at step 4.

### A2: Account Does Not Exist Yet

**Trigger:** No account has the principal's email at authentication time (step 2). This happens on the first OIDC login, before `/auth/oidc-login` has provisioned the account (UC-001).
**Flow:**

1. System attaches no id. Authentication does not fail because of this.
2. The request continues. `/auth/oidc-login` provisions the account as the system administrator (A1).
3. If the same request later writes records as the new account, System looks the id up in its own transaction, as it does today (BR-113-4).
4. The next request finds the account at step 2.

### A3: API Key

**Trigger:** The request authenticates with an API key (step 2).
**Flow:**

1. The API-key provider has already loaded the key's owner. It attaches the owner's id directly.
2. System does not run a second lookup (BR-113-3).
3. Use case continues at step 4.

### A4: Database Busy During the Lookup

**Trigger:** The lookup at step 2 fails with `SQLITE_BUSY`.
**Flow:**

1. System retries the lookup under the same policy as the identity lookup it runs beside (BR-109-3).
2. If the retries succeed, the use case continues at step 3.
3. If they are exhausted, System answers 503 with `Retry-After` (BR-109-1). No record is written.

### A5: Principal Changed After the Lookup

**Trigger:** Something replaced the principal after the id was attached. Examples: a `@RunAs` section, or a test augmentor that swaps the principal (step 5).
**Flow:**

1. The stored id belongs to a different principal, so System ignores it (BR-113-5).
2. System applies A1 if the new identity is the system administrator. Otherwise it applies the A2 fallback.

### A6: Account Removed During the Session

**Trigger:** The account was deleted after the session was established (step 2).
**Flow:**

1. The lookup finds nothing, and no id is attached.
2. A write as that account fails with the same authentication error as today. No record is written without an author.

## Postconditions

### Success Postconditions

- Every created or changed record carries the same creator and modifier values it would carry today.
- Entity lifecycle callbacks make no database calls.
- A request that writes N records runs at most one account lookup, not N.

### Failure Postconditions

- The request fails with the errors it gets today: an authentication error for an unknown account (A6), or 503 for exhausted contention retries (A4).
- No record is written without a creator or modifier.

## Business Rules

### BR-113-1: Lifecycle Callbacks Do Not Touch the Database

Entity lifecycle callbacks (`AbstractEntityListener` and any listener added later) use only in-memory state: the clock and the security identity. They never query, load or reference an entity, and never call a service method that does. Hibernate ORM 8 enforces part of this at runtime, and only for the flushing session. The ArchUnit test `EntityListenerTest` enforces direct use at build time, so a violation already fails on Quarkus 3.40: no repository, `Db` or `EntityManager` in a class that declares a callback, and no `CurrentUserService` method other than `currentUserID()`. While this use case is deferred, `currentUserID()` still runs its lookup, in a transaction of its own.

### BR-113-2: Resolve Once per Authentication

The account id is resolved while the request is authenticated, from the authenticated principal, and stored as an attribute of the security identity. Cookie sessions are re-authenticated on every request, so for them this means one lookup per request, on the unique `uc_user_email` index. It replaces one lookup per written row and one per call to `currentUserID()`. Read-only requests pay for one lookup they do not need. That is accepted, because a lookup before the transaction starts never needs a second connection.

### BR-113-3: A Provider That Has the Account Attaches It

An identity provider that has already loaded the account (the API-key provider) attaches the id itself. The resolving step skips any identity that already carries an id.

### BR-113-4: The Fallback Never Uses the Writing Session

When the identity carries no usable id (A2, A5), `currentUserID()` falls back to today's lookup, in its own transaction. It never uses the session that is writing. In production this happens on the first OIDC login only. In tests it happens when a test creates its user after the security context was set up.

### BR-113-5: The Id Is Bound to Its Principal

The id is stored together with the principal name it was resolved for. `currentUserID()` uses it only while the identity's principal still has that name.

### BR-113-6: Contention Is Handled Like the Identity Lookup

The authentication-time lookup runs under `SqliteBusyRetries` (BR-109-3), and exhausted retries map to 503 (BR-109-1). An account that does not exist is not an authentication failure (A2).

### BR-113-7: Tests Need No Per-Test Changes

There are 351 `@TestSecurity` usages in 64 test classes. A single test-scoped `TestSecurityIdentityAugmentor` bean resolves the id for every test identity, the same way production does. Tests whose user does not exist yet when the security context is set up use the fallback (BR-113-4).

### BR-113-8: Stored Values Do Not Change

`userErstellt` and `userMutiert` keep storing the account id as `ID#getId()` does today. There is no migration. Envers audit tables (NFR-004) are not affected: the project has no `RevisionListener`, and Envers does not read the current user.

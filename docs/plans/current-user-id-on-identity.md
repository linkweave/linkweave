# Current user id on the security identity: implementation plan

Plan for [UC-113](../use_cases/UC-113-resolve-current-user-at-authentication.md) / NFR-033.
Baseline: `main` at `ed16246` (Quarkus 3.40.1.2, Hibernate ORM 7.4.9).

There are two changes, and they can ship separately:

- **Step 1** is the one line Hibernate ORM 8 needs. It is verified in the Quarkus 4.0.1 trial and changes nothing else. **Status: done.**
- **Steps 2–7** move the lookup out of the write path. **Status: deferred on 2026-12-21.** The measured gain is too small for the amount of code, and a request-scoped cache gets the same gain (see [Costs and decisions](#costs-and-decisions)).

---

## Step 1: the listener stops loading the User entity

`api/src/main/java/org/linkweave/api/shared/abstractentity/AbstractEntityListener.java`, in `prePersist` and `preUpdate`:

```java
// before
currentUserService.currentUserRef().getId().getId()
// after
currentUserService.currentUserID().getId()
```

The stored value stays the same: `ID#getId()` of the same id. The call that disappears is `getReference` on the flushing session, the only thing Hibernate ORM 8 rejected.

What the 2026-11-30 trial measured on Quarkus 4.0.1 / ORM 8.0.0.CR2:

- **Before:** 353 tests failed with `Session method called from entity lifecycle callback`.
- **After this line alone:** the full suite showed 0 such errors.

Hibernate tracks the prohibition per session, and today's lookup (`UserRepo.findBenutzerIdFromBenutzername`, `REQUIRES_NEW`) runs in a session of its own.

`EntityListenerTest` (ArchUnit, `api/shared/archunit`) guards this line. A class that declares a JPA lifecycle callback must not depend on a repository, `org.linkweave.infrastructure.db..` or `EntityManager`, and `currentUserID()` is the only `CurrentUserService` method it may use. `currentUserName()` is excluded too: for the system administrator it loads the account through `UserRepo.getSystemAdmin()`, which joins the caller's transaction. The rule fails against the "before" line.

## Step 2: the attribute

New `org.linkweave.api.shared.user.CurrentUserIdAttribute`:

```java
/** The account id resolved for {@code principal} while the request was authenticated (UC-113). */
public record CurrentUserIdAttribute(String principal, ID<User> userId) {
    public static final String KEY = "linkweave.current-user-id";

    public static SecurityIdentity attach(SecurityIdentity identity, ID<User> userId) {
        String principal = identity.getPrincipal().getName();
        return QuarkusSecurityIdentity.builder(identity)
            .addAttribute(KEY, new CurrentUserIdAttribute(principal, userId))
            .build();
    }
}
```

The record keeps the principal next to the id because of BR-113-5. `@RunAs` and `CustomTestSecurityIdentityAugmentor` both replace the principal on an identity that may already carry an id.

## Step 3: the augmentor

New `org.linkweave.infrastructure.security.CurrentUserIdAugmentor`.

**Why it lives there.** `LayeringTest#test_layer_boundaries_entities_codeUnits` lets only database-layer classes, services and `org.linkweave.infrastructure..` call repositories and `SqliteBusyRetries`. Both service stereotypes are `@RequestScoped`, and an augmentor must be `@ApplicationScoped`. So the augmentor can't be a service, and infrastructure is the layer that may wrap the lookup in the retry policy. `RetryingApiKeyIdentityProvider` already depends on `org.linkweave.api..` from infrastructure the same way.

```java
@ApplicationScoped
@RequiredArgsConstructor
public class CurrentUserIdAugmentor implements SecurityIdentityAugmentor {

    /** Test-only observability, the same pattern as RetryingTrustedIdentityProvider.DELEGATE_SUBSCRIPTIONS. */
    static final AtomicLong LOOKUPS = new AtomicLong();

    private final UserRepo userRepo;

    @Override
    public Uni<SecurityIdentity> augment(SecurityIdentity identity, AuthenticationRequestContext context) {
        if (identity.isAnonymous()
            || identity.getAttribute(CurrentUserIdAttribute.KEY) != null   // BR-113-3: API key
            || identity.hasRole(BerechtigungName.SYSTEM_ADMIN)) {          // A1: fixed id, no lookup
            return Uni.createFrom().item(identity);
        }
        Optional<EmailAddress> email = parseWithoutThrowing(identity.getPrincipal().getName());
        if (email.isEmpty()) {
            return Uni.createFrom().item(identity);   // currentUserID() keeps today's error for these
        }
        return SqliteBusyRetries.retryWhileBusy(context.runBlocking(() -> {   // BR-113-6
            LOOKUPS.incrementAndGet();
            return userRepo.findBenutzerIdFromBenutzername(email.get())
                .map(id -> CurrentUserIdAttribute.attach(identity, id))
                .orElse(identity);                                            // A2: not an auth failure
        }));
    }
}
```

Notes:

- **Re-running on retry.** `retryWhileBusy` re-subscribes, and re-subscribing `runBlocking` runs the supplier again: a new transaction and a new WAL snapshot. `RetryingApiKeyIdentityProvider` depends on the same behaviour.
- **Request scope.** `UserRepo` is `@RequestScoped`. `ApiKeyIdentityProvider` already calls a `@RequestScoped` service inside `runBlocking`, and that works here. If the augmentor ever runs without an active request context, move the call into a small `@ApplicationScoped` bean with `@ActivateRequestContext`. That is the pattern the Quarkus security-customization guide documents.
- **When it runs.** `quarkus.http.auth.proactive=false`, so the identity is resolved on first use. Every `@JaxResource` has a class-level security annotation. The `@PermitAll` endpoints (ping, register, Sentry tunnel, dev time travel) don't write as a real user: register provisions as the system admin. So for writing endpoints, the security check resolves the identity before the resource's transaction starts. Step 7's count test checks this rather than relying on it.
- **Ordering.** Augmentor priority ordering was not checked. Correctness doesn't depend on it, because the id is bound to its principal (BR-113-5).

## Step 4: `CurrentUserServiceImpl.currentUserID()`

```java
public ID<User> currentUserID() {
    requireNotAnonymous();
    if (isSystemAdmin()) {
        return User.getSystemAdminId();
    }
    SecurityIdentity identity = association.getIdentity();
    String principal = identity.getPrincipal().getName();
    CurrentUserIdAttribute resolved = identity.getAttribute(CurrentUserIdAttribute.KEY);
    if (resolved != null && resolved.principal().equals(principal)) {
        return resolved.userId();
    }
    FALLBACK_LOOKUPS.incrementAndGet();                       // test-only observability
    return repo.findBenutzerIdFromBenutzername(parsePrincipalNameAsEmail(principal))   // BR-113-4
        .orElseThrow(...);                                    // unchanged
}
```

- `currentUser()` and `currentUserRef()` keep calling `currentUserID()`, so every caller gets the attribute path without changes.
- `findCurrentUser()` and `currentUserName()` don't look up the id and stay as they are.
- The `UserRepo` comment about `REQUIRES_NEW` and stack overflows stays: the fallback still needs it.

## Step 5: the API-key path attaches the id itself

- `ApiKeyIdentityProvider.ApiKeyIdentityData` gets an `ID<User> userId` component.
- `ApiKeyService.buildIdentityFromApiKey` passes `user.getId()`. The user is already loaded there, so this adds no query.
- `ApiKeyIdentityProvider.authenticateBlocking` adds `CurrentUserIdAttribute.KEY` next to the existing `auth-method` attribute.

The augmentor then skips these identities (BR-113-3).

## Step 6: tests resolve the id the same way

New test-scoped bean `org.linkweave.api.auth.CurrentUserIdTestSecurityAugmentor implements io.quarkus.test.security.TestSecurityIdentityAugmentor` (`@ApplicationScoped`, `augment` annotated `@ActivateRequestContext`). It runs the same lookup synchronously and calls `CurrentUserIdAttribute.attach`.

What the 3.40.1.2 bytecode of `QuarkusSecurityTestExtension` shows:

- A `TestSecurityIdentityAugmentor` bean applies to every `@TestSecurity` identity. That covers the 351 usages in 64 classes without editing any of them.
- It runs **before** the per-test `@TestSecurity#augmentors`. `AuthResourceITest`'s `CustomTestSecurityIdentityAugmentor` then swaps the principal, and BR-113-5 makes `currentUserID()` ignore the stale id.

This bean is not needed for correctness: without it, every test would go through the fallback. It exists so the whole suite exercises the attribute path, not only the dedicated tests.

Tests that create their user after setup still go through the fallback and stay green unchanged:

- `ApiKeyResourceITest#shouldRejectCreate_whenMaxActiveKeysReached` (`maxkeys@example.com`)
- `AuthResourceITest` (`user_1`..`user_3`)

## Step 7: tests

| Test | What it proves |
| --- | --- |
| `CurrentUserIdAugmentorITest` | Real form login (`/j_security_check`, cookie `linkweave-credential`, as in `RetryingTrustedIdentityProviderITest`), then one request that creates several records: `LOOKUPS` +1, `FALLBACK_LOOKUPS` +0, every record's `userErstellt` is test@example.com's id. |
| same class | An API-key request that writes: `LOOKUPS` +0, `FALLBACK_LOOKUPS` +0 (BR-113-3). |
| `CurrentUserServiceImplTest` (unit) | Matching attribute: no repo call. Principal mismatch: fallback (BR-113-5). `SYSTEM_ADMIN`: fixed id. No attribute: fallback (BR-113-4). |
| import commit (extend `ImportReviewResourceITest`) | Committing N bookmarks runs `FALLBACK_LOOKUPS` +0. Today the same commit runs one lookup per row. |
| contention | A `SQLITE_BUSY` during the augmentor's lookup is retried, and an exhausted retry answers 503. Follow `SqliteBusyContentionInjectionITest`. |

## Verification

1. `cd api && ./mvnw verify`, the CI build, with coverage on.
2. Port the change to the Quarkus 4 trial worktree. Expect 0 `Session method called from entity lifecycle callback`. Expect the remaining failures to be only the known ones: Jackson primitives (`fail-on-null-for-primitives`), Prometheus `_total`, and the SSE disconnect test.
3. Running app: log in with the form, create a bookmark, and check that `userErstellt` matches the account id in `developer-local-settings/linkweave.db`.

## Costs and decisions

- **One extra query on read-only cookie requests.** The augmentor runs on every authenticated request, including requests that write nothing. It is one indexed `select id from User where email = ?` (`uc_user_email`), next to the lookup by the same email that `quarkus-security-jpa` already runs for the cookie. In exchange, no lookup happens during a write transaction, so no second pooled connection is opened while the request holds its own.
- **Preferred if this is picked up again: a request-scoped cache** of the id in `CurrentUserServiceImpl`, about 10 lines. In the 2026-11-30 benchmark it cut an import of 1,000 bookmarks from 148 ms to 124 ms, and from 2,012 sessions to 2. That is the whole gain this plan is after. What Steps 2–7 add is that the one remaining lookup moves out of the write transaction, so a writing request never holds a second connection. The cache has to be bound to the principal, for the same reason as BR-113-5.
- **Rejected: Hibernate 8 core auditing (`ChangesetListener`) or Envers.** Both record who made a change in the audit tables, not in `userErstellt`/`userMutiert`.

## Commit order

1. `docs`: UC-113, NFR-033, the diagram, this plan.
2. `fix(db)`: Step 1. Small enough to cherry-pick onto a Quarkus 4 branch by itself.
3. `refactor(auth)`: Steps 2–7.

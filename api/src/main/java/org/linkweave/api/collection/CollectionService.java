package org.linkweave.api.collection;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.linkweave.api.benutzer.UserRepo;
import org.linkweave.api.bookmark.AutoTagRuleService;
import org.linkweave.api.bookmark.BookmarkService;
import org.linkweave.api.bookmark.SavedSearchService;
import org.linkweave.api.bookmark.TagService;
import org.linkweave.api.bookmark.folder.FolderService;
import org.linkweave.api.bookmark.property.PropertyDefinitionService;
import org.linkweave.api.collection.favicon.BrowserFetchAllowlist;
import org.linkweave.api.shared.user.CurrentUserService;
import org.linkweave.api.shared.user.User;
import org.linkweave.api.types.emailaddress.EmailAddress;
import org.linkweave.api.types.id.ID;
import org.linkweave.infrastructure.errorhandling.AppValidationException;
import org.linkweave.infrastructure.errorhandling.AppValidationMessage;
import org.linkweave.infrastructure.stereotypes.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class CollectionService {

    private static final String DEFAULT_COLLECTION_NAME = "My Bookmarks";

    private final CollectionRepo collectionRepo;
    private final CollectionAccessRepo collectionAccessRepo;
    private final FolderService folderService;
    private final TagService tagService;
    private final AutoTagRuleService autoTagRuleService;
    private final BookmarkService bookmarkService;
    private final PropertyDefinitionService propertyDefinitionService;
    private final SavedSearchService savedSearchService;
    private final UserRepo userRepo;
    private final CurrentUserService currentUserService;

    /**
     * The user's default collection. A user who has access to collections but no
     * default gets the oldest of them as their default. Only a user without access
     * to any collection gets a new one (UC-001).
     */
    public Collection getDefaultCollectionOrAutoprovision(@NonNull User user) {
        return collectionRepo.findDefaultByUser(user.getId())
            .or(() -> promoteOldestCollection(user.getId(), null))
            .orElseGet(() -> provisionDefaultCollection(user));
    }

    /**
     * Makes the oldest collection the user has access to, other than the excluded
     * one, their default. Empty if there is none.
     */
    private Optional<Collection> promoteOldestCollection(
        @NonNull ID<User> userId,
        @Nullable ID<Collection> excludedId
    ) {
        Optional<Collection> oldest = collectionAccessRepo.findByUser(userId).stream()
            .map(CollectionAccess::getCollection)
            .filter(collection -> !collection.getId().equals(excludedId))
            .min(Comparator.comparing(Collection::getTimestampErstellt)
                .thenComparing(collection -> collection.getId().getUUID()));
        oldest.ifPresent(collection -> collectionAccessRepo.setDefaultForUser(userId, collection.getId()));
        return oldest;
    }

    private Collection provisionDefaultCollection(@NonNull User user) {
        Collection collection = new Collection(DEFAULT_COLLECTION_NAME, user);
        collectionRepo.persistAndFlush(collection);
        collectionAccessRepo.persistAndFlush(new CollectionAccess(collection, user, CollectionRole.OWNER, true));
        return collection;
    }

    public void saveCollection(@NonNull Collection collection) {
        collectionRepo.persist(collection);
    }

    public List<CollectionSummaryJson> findCollectionsForUser(@NonNull User user) {
        return collectionAccessRepo.findCollectionSummariesForUser(user.getId());
    }

    public List<ID<Collection>> findCollectionIdsForCurrentUser() {
        return collectionAccessRepo.findByUser(currentUserService.currentUserID()).stream()
            .map(CollectionAccess::getCollection)
            .map(Collection::getId)
            .toList();
    }

    public void setDefaultCollection(@NonNull ID<Collection> collectionId, @NonNull User user) {
        collectionAccessRepo.setDefaultForUser(user.getId(), collectionId);
    }

    public Collection getCollection(@NonNull ID<Collection> collectionId) {
        return collectionRepo.getById(collectionId);
    }

    @NonNull
    public CollectionSummaryJson createCollection(@NonNull String name, @NonNull User owner) {
        Collection collection = new Collection(name, owner);
        collectionRepo.persistAndFlush(collection);

        CollectionAccess access = new CollectionAccess(collection, owner, CollectionRole.OWNER, false);
        collectionAccessRepo.persistAndFlush(access);

        return new CollectionSummaryJson(
            collection.getId(),
            collection.getName(),
            false,
            CollectionRole.OWNER,
            false
        );
    }

    /**
     * Turns LLM tag suggestions on or off for one collection (UC-112 FR-105).
     *
     * <p>Separate from {@link #updateCollection} because the authorization
     * differs: that one is owner-or-admin, this is any member (BR-112-5).
     * Authorization itself is the resource's job, per the layering rules.
     */
    public void updateAiTagging(@NonNull ID<Collection> collectionId, boolean enabled) {
        Collection collection = collectionRepo.getById(collectionId);
        collection.setAiTaggingEnabled(enabled);
        collectionRepo.persistAndFlush(collection);
    }

    /**
     * Whether the collection allows LLM tag suggestions (UC-112 BR-112-3).
     *
     * <p>Reads through {@code getById}, so an unknown collection throws rather
     * than answering "enabled" — the fail-closed direction BR-112-6 requires,
     * since failing open here would send content a member asked to be withheld.
     */
    public boolean isAiTaggingEnabled(@NonNull ID<Collection> collectionId) {
        return collectionRepo.getById(collectionId).isAiTaggingEnabled();
    }

    @NonNull
    public CollectionSummaryJson updateCollection(
        @NonNull ID<Collection> collectionId,
        @NonNull String name,
        @Nullable String browserFetchAllowlist,
        boolean screenshotEnabled,
        @NonNull User user,
        @Nullable CollectionRole callerRole
    ) {
        Collection collection = collectionRepo.getById(collectionId);
        // Renaming a collection is owner-only; admins keep the existing name.
        if (callerRole == CollectionRole.OWNER) {
            collection.setName(name);
        }
        BrowserFetchAllowlist parsed = BrowserFetchAllowlist.parse(browserFetchAllowlist);
        collection.setBrowserFetchAllowlist(parsed.patterns().isEmpty() ? null : String.join("\n", parsed.patterns()));
        collection.setScreenshotEnabled(screenshotEnabled);
        collectionRepo.persistAndFlush(collection);

        CollectionAccess access = collectionAccessRepo.findByUser(user.getId()).stream()
            .filter(a -> a.getCollection().getId().equals(collectionId))
            .findFirst()
            .orElseThrow();

        boolean shared = collectionAccessRepo.findByCollection(collectionId).size() > 1;

        return new CollectionSummaryJson(
            collection.getId(),
            collection.getName(),
            access.isDefault(),
            access.getRole(),
            shared
        );
    }

    public void deleteCollection(@NonNull ID<Collection> collectionId, @NonNull User user) {
        LOG.info("Deleting collection with ID: {}", collectionId);
        var userAccesses = collectionAccessRepo.findByUser(user.getId());
        boolean isDefault = userAccesses.stream()
            .anyMatch(a -> a.getCollection().getId().equals(collectionId) && a.isDefault());
        boolean hasOtherCollection = userAccesses.stream()
            .anyMatch(a -> !a.getCollection().getId().equals(collectionId));

        if (isDefault && !hasOtherCollection) {
            throw new AppValidationException(AppValidationMessage.cantDeleteLastCollection());
        }

        deleteCollectionWithContents(collectionId);
    }

    /**
     * Deletes a collection together with every row that references it, including
     * all members' access rows.
     *
     * <p>The single place that knows what a collection consists of: every path
     * that removes a collection goes through here, so an entity with a foreign
     * key to {@code Collection} has to be added to this cascade only.
     *
     * <p>Every member who had it as their default gets a new one (BR-056). It does
     * not protect a user's last collection; {@link #deleteCollection} does.
     */
    public void deleteCollectionWithContents(@NonNull ID<Collection> collectionId) {
        bookmarkService.deleteByCollection(collectionId);
        folderService.deleteByCollection(collectionId);
        tagService.deleteByCollection(collectionId);
        autoTagRuleService.deleteByCollection(collectionId);
        propertyDefinitionService.deleteByCollection(collectionId);
        savedSearchService.deleteByCollection(collectionId);

        for (ID<User> userId : collectionAccessRepo.findUserIdsWithDefault(collectionId)) {
            moveDefaultAwayFrom(collectionId, userId);
        }
        for (CollectionAccess access : collectionAccessRepo.findByCollection(collectionId)) {
            collectionAccessRepo.remove(access.getId());
        }

        collectionRepo.remove(collectionId);
    }

    /**
     * Makes the user's oldest other collection their default. A user without
     * another collection gets a new one from
     * {@link #getDefaultCollectionOrAutoprovision} once this access row is gone.
     */
    private void moveDefaultAwayFrom(@NonNull ID<Collection> collectionId, @NonNull ID<User> userId) {
        promoteOldestCollection(userId, collectionId);
    }

    @NonNull
    public List<CollectionMemberJson> listMembers(@NonNull ID<Collection> collectionId) {
        return collectionAccessRepo.findByCollection(collectionId).stream()
            .map(access -> new CollectionMemberJson(
                access.getUser().getId(),
                access.getUser().getEmail().getAddress(),
                access.getUser().getVornameName(),
                access.getRole()
            ))
            .toList();
    }

    @NonNull
    public CollectionMemberJson shareWithUser(
        @NonNull ID<Collection> collectionId,
        @NonNull EmailAddress targetEmail,
        @Nullable CollectionRole requestedRole,
        @NonNull User currentUser
    ) {

        if (targetEmail.equals(currentUser.getEmail())) {
            throw new AppValidationException(AppValidationMessage.shareCannotShareWithSelf());
        }

        CollectionRole effectiveRole = requestedRole == null ? CollectionRole.MEMBER : requestedRole;
        // A collection has exactly one (immutable) owner — OWNER can never be granted here.
        // Who may grant ADMIN is enforced in the resource layer.
        if (effectiveRole == CollectionRole.OWNER) {
            throw new AppValidationException(AppValidationMessage.shareCannotAssignOwner());
        }

        var targetUser = userRepo.findByEmail(targetEmail)
            .orElseThrow(() -> new AppValidationException(AppValidationMessage.shareUserNotFound(targetEmail.toString())));

        boolean alreadyHasAccess = collectionAccessRepo.hasAccess(targetUser.getId(), collectionId);
        if (alreadyHasAccess) {
            throw new AppValidationException(AppValidationMessage.shareAlreadyHasAccess());
        }

        CollectionAccess access = new CollectionAccess(
            collectionRepo.getById(collectionId),
            targetUser,
            effectiveRole,
            false
        );
        collectionAccessRepo.persistAndFlush(access);

        return new CollectionMemberJson(
            targetUser.getId(),
            targetUser.getEmail().getAddress(),
            targetUser.getVornameName(),
            effectiveRole
        );
    }

    public void revokeAccess(@NonNull ID<Collection> collectionId, @NonNull ID<User> targetUserId) {
        CollectionAccess accessToRevoke = collectionAccessRepo
            .findByUserAndCollectionOptional(targetUserId, collectionId)
            .orElseThrow(() -> new AppValidationException(AppValidationMessage.collectionMemberNotFound()));

        // The owner can never be removed — a collection must always remain manageable.
        // Whether an admin may remove another admin is enforced in the resource layer.
        if (accessToRevoke.getRole() == CollectionRole.OWNER) {
            throw new AppValidationException(AppValidationMessage.cannotRevokeOwner());
        }

        if (accessToRevoke.isDefault()) {
            moveDefaultAwayFrom(collectionId, targetUserId);
        }
        collectionAccessRepo.remove(accessToRevoke.getId());
    }

    /**
     * Changes an existing member's role between {@code MEMBER} and {@code ADMIN}.
     * The OWNER's role is immutable and {@code OWNER} cannot be assigned here.
     * Who may trigger a given transition (owner-only, except an admin stepping
     * themselves down) is enforced in the resource layer.
     */
    @NonNull
    public CollectionMemberJson changeMemberRole(
        @NonNull ID<Collection> collectionId,
        @NonNull ID<User> targetUserId,
        @NonNull CollectionRole newRole
    ) {
        if (newRole == CollectionRole.OWNER) {
            throw new AppValidationException(AppValidationMessage.cannotChangeOwnerRole());
        }

        CollectionAccess target = collectionAccessRepo
            .findByUserAndCollectionOptional(targetUserId, collectionId)
            .orElseThrow(() -> new AppValidationException(AppValidationMessage.collectionMemberNotFound()));
        if (target.getRole() == CollectionRole.OWNER) {
            throw new AppValidationException(AppValidationMessage.cannotChangeOwnerRole());
        }

        // target is already managed; the UPDATE is flushed by the surrounding transaction.
        target.setRole(newRole);

        return new CollectionMemberJson(
            target.getUser().getId(),
            target.getUser().getEmail().getAddress(),
            target.getUser().getVornameName(),
            newRole
        );
    }
}


package org.linkweave.api.auth;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.linkweave.api.benutzer.UserRepo;
import org.linkweave.api.collection.Collection;
import org.linkweave.api.collection.CollectionAccess;
import org.linkweave.api.collection.CollectionAccessRepo;
import org.linkweave.api.collection.CollectionRepo;
import org.linkweave.api.collection.CollectionService;
import org.linkweave.api.shared.auth.Permission;
import org.linkweave.api.shared.user.CurrentUserService;
import org.linkweave.api.shared.user.User;
import org.linkweave.api.types.id.ID;
import org.linkweave.infrastructure.errorhandling.AppAuthException;
import org.linkweave.infrastructure.stereotypes.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {

    private final UserRepo userRepo;
    private final CollectionRepo collectionRepo;
    private final CollectionAccessRepo collectionAccessRepo;
    private final CollectionService collectionService;
    private final CurrentUserService currentUserService;
    private final UserSettingsService userSettingsService;

    public @NonNull UserInfoJson buildCurrentUserInfo(@NonNull String email, @NonNull Set<String> roles) {
        User user = currentUserService.findCurrentUser().orElseThrow(AppAuthException::new);
        Collection collection = collectionService.getDefaultCollectionOrAutoprovision(user);
        UserSettingsJson settings = userSettingsService.getSettingsForUser(user);
        Set<Permission> permissions = roles.stream()
            .map(Permission::fromName)
            .flatMap(Optional::stream)
            .collect(Collectors.toUnmodifiableSet());
        return new UserInfoJson(
            user.getId(),
            email,
            user.getVorname(),
            user.getNachname(),
            permissions,
            collection.getId(),
            settings
        );
    }

    /**
     * Hard-deletes the given user and everything they own — collections with
     * all their contents, and all CollectionAccess rows (both grants on the
     * user's own collections and the user's memberships of other people's
     * collections). UserPermission rows cascade automatically via
     * {@code User.berechtigungen}.
     *
     * Bypasses the "can't delete last collection" guard used by the regular
     * collection-delete path — when the user is going away there is no last
     * collection to preserve.
     */
    @Transactional
    public void hardDeleteUser(@NonNull ID<User> userId) {
        LOG.info("Hard-deleting user with ID: {}", userId);

        // 1. Drop all of the user's access rows. Step 2 deletes by collection, so it
        // never reaches their memberships of other people's collections. Done first so
        // that step 2 doesn't pick new defaults for a user who is going away.
        List<CollectionAccess> memberships = collectionAccessRepo.findByUser(userId);
        for (CollectionAccess access : memberships) {
            collectionAccessRepo.remove(access.getId());
        }

        // 2. Delete every collection the user owns. Deliberately not
        // deleteCollection(), whose last-collection guard doesn't apply when the
        // owner itself is being deleted.
        for (Collection collection : collectionRepo.findByOwner(userId)) {
            collectionService.deleteCollectionWithContents(collection.getId());
        }

        // Remove settings (may not exist for legacy users — bulk delete is a no-op if absent).
        userSettingsService.deleteSettingsForUser(userId);

        // Finally remove the user. UserPermission cascades via the
        // User.berechtigungen @OneToMany(cascade = ALL, orphanRemoval = true).
        userRepo.remove(userId);
    }
}

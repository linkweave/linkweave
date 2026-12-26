package org.linkweave.api.collection.favicon;

import java.time.temporal.ChronoUnit;

import org.linkweave.api.types.id.ID;
import io.quarkus.security.Authenticated;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Response;
import lombok.RequiredArgsConstructor;
import org.linkweave.api.bookmark.Bookmark;
import org.linkweave.api.bookmark.BookmarkService;
import org.linkweave.api.collection.Collection;
import org.linkweave.api.shared.auth.AuthorizationService;
import io.smallrye.faulttolerance.api.RateLimit;
import org.linkweave.infrastructure.db.NotRetryableOnSqliteBusy;
import org.linkweave.infrastructure.stereotypes.JaxResource;

// SmallRye @RateLimit is a per-method global bucket (not per-user / per-IP), so
// this guard has to accommodate the legitimate fan-out of a fresh page load.
@RateLimit(value = 15000, window = 1, windowUnit = ChronoUnit.MINUTES)
@JaxResource
@RequiredArgsConstructor
@Authenticated
@Path("/collections/{collectionId}/bookmarks/{bookmarkId}/favicon")
@NotRetryableOnSqliteBusy(because = "GET getFavicon() fetches the icon from a third-party host on "
    + "a cache miss (FaviconService -> FaviconFetcherService.fetchFor). Re-running it would repeat "
    + "the outbound request.")
public class FaviconResource {

    private final FaviconService faviconService;
    private final BookmarkService bookmarkService;
    private final AuthorizationService authorizationService;

    /**
     * Runs outside a transaction, so that each database read below returns its
     * connection to the pool before the icon is fetched. With the
     * {@code @Transactional} that {@code @JaxResource} contributes, the access check
     * would hold one until the third-party host answers. See
     * {@code ExternalFetchStallITest}.
     */
    @GET
    @Authenticated
    @Transactional(TxType.NOT_SUPPORTED)
    public Response getFavicon(
        @PathParam("collectionId") ID<Collection> collectionId,
        @PathParam("bookmarkId") ID<Bookmark> bookmarkId
    ) {
        // Scalar collection-id lookup instead of loading the entity: this
        // endpoint fans out once per visible bookmark, and concurrent entity
        // loads race in Hibernate's shared UTC calendar (HHH-20355).
        ID<Collection> owningCollectionId = bookmarkService.getBookmarkCollectionId(bookmarkId);
        authorizationService.requireCollectionAccess(owningCollectionId);
        authorizationService.requireSameCollection(owningCollectionId, collectionId);
        return faviconService.getFavicon(bookmarkId)
            .map(c -> Response.ok(c.bytes()).header("Content-Type", c.contentType())
                .header("Cache-Control", "private, max-age=86400")
                .build())
            .orElseGet(() -> Response.noContent().build());
    }
}

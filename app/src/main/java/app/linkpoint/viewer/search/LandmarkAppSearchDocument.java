package app.linkpoint.viewer.search;

import androidx.annotation.NonNull;
import androidx.appsearch.annotation.Document;
import androidx.appsearch.app.AppSearchSchema.StringPropertyConfig;

/**
 * AppSearch document schema for a Second Life / OpenSimulator landmark or recent teleport
 * destination, scoped to an account-specific namespace.
 */
@Document(name = "LinkpointLandmark")
public final class LandmarkAppSearchDocument {

    @Document.Namespace
    @NonNull
    private final String namespace;

    @Document.Id
    @NonNull
    private final String id;

    @Document.StringProperty(indexingType = StringPropertyConfig.INDEXING_TYPE_PREFIXES)
    @NonNull
    private final String name;

    @Document.StringProperty(indexingType = StringPropertyConfig.INDEXING_TYPE_PREFIXES)
    @NonNull
    private final String regionName;

    @Document.LongProperty
    private final long x;

    @Document.LongProperty
    private final long y;

    @Document.LongProperty
    private final long z;

    @Document.StringProperty
    @NonNull
    private final String assetId;

    @Document.StringProperty
    @NonNull
    private final String startLocationUri;

    @Document.BooleanProperty
    private final boolean favorite;

    @Document.StringProperty
    @NonNull
    private final String deepLinkUri;

    public LandmarkAppSearchDocument(
            @NonNull String namespace,
            @NonNull String id,
            @NonNull String name,
            @NonNull String regionName,
            long x,
            long y,
            long z,
            @NonNull String assetId,
            @NonNull String startLocationUri,
            boolean favorite,
            @NonNull String deepLinkUri) {
        this.namespace = namespace;
        this.id = id;
        this.name = name;
        this.regionName = regionName;
        this.x = x;
        this.y = y;
        this.z = z;
        this.assetId = assetId;
        this.startLocationUri = startLocationUri;
        this.favorite = favorite;
        this.deepLinkUri = deepLinkUri;
    }

    @NonNull
    public String getNamespace() {
        return namespace;
    }

    @NonNull
    public String getId() {
        return id;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getRegionName() {
        return regionName;
    }

    public long getX() {
        return x;
    }

    public long getY() {
        return y;
    }

    public long getZ() {
        return z;
    }

    @NonNull
    public String getAssetId() {
        return assetId;
    }

    @NonNull
    public String getStartLocationUri() {
        return startLocationUri;
    }

    public boolean isFavorite() {
        return favorite;
    }

    @NonNull
    public String getDeepLinkUri() {
        return deepLinkUri;
    }
}

package app.linkpoint.viewer.search;

import androidx.annotation.NonNull;
import androidx.appsearch.annotation.Document;
import androidx.appsearch.app.AppSearchSchema.StringPropertyConfig;

/**
 * AppSearch document schema for a Second Life / OpenSimulator friend, scoped to an
 * account-specific namespace. Intentionally excludes private chat message bodies and credentials.
 */
@Document(name = "LinkpointFriend")
public final class FriendAppSearchDocument {

    @Document.Namespace
    @NonNull
    private final String namespace;

    @Document.Id
    @NonNull
    private final String id;

    @Document.StringProperty(indexingType = StringPropertyConfig.INDEXING_TYPE_PREFIXES)
    @NonNull
    private final String displayName;

    @Document.StringProperty
    @NonNull
    private final String agentId;

    @Document.BooleanProperty
    private final boolean online;

    @Document.StringProperty
    @NonNull
    private final String deepLinkUri;

    public FriendAppSearchDocument(
            @NonNull String namespace,
            @NonNull String id,
            @NonNull String displayName,
            @NonNull String agentId,
            boolean online,
            @NonNull String deepLinkUri) {
        this.namespace = namespace;
        this.id = id;
        this.displayName = displayName;
        this.agentId = agentId;
        this.online = online;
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
    public String getDisplayName() {
        return displayName;
    }

    @NonNull
    public String getAgentId() {
        return agentId;
    }

    public boolean isOnline() {
        return online;
    }

    @NonNull
    public String getDeepLinkUri() {
        return deepLinkUri;
    }
}

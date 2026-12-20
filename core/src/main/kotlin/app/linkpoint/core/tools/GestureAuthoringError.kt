package app.linkpoint.core.tools

import java.io.IOException

/**
 * Typed error codes for gesture creation and upload operations in [app.linkpoint.core.ViewerSession],
 * allowing UI layers to render localized error messages without adding Android resource
 * dependencies to `:core`.
 */
enum class GestureAuthoringError {
    LIBRARY_GESTURE_READ_ONLY,
    NO_MODIFY_PERMISSION,
    LIBRARY_FOLDER_READ_ONLY,
    CAPABILITY_UNAVAILABLE,
    UPDATE_REQUEST_HTTP_ERROR,
    MALFORMED_UPDATE_RESPONSE,
    UPLOAD_DENIED_BY_REGION,
    UPLOAD_HTTP_ERROR,
    SAVE_FAILED_STATE,
    CREATE_TIMEOUT,
}

/** Common contract for typed gesture authoring exceptions preserving standard JVM exception types. */
interface GestureAuthoringFailure {
    val error: GestureAuthoringError
    val itemName: String?
    val httpStatus: Int?
    val detail: String?
}

/** Validation or permission failure (`IllegalArgumentException` subclass) during gesture authoring. */
class GestureAuthoringValidationException(
    override val error: GestureAuthoringError,
    message: String,
    override val itemName: String? = null,
    override val detail: String? = null,
) : IllegalArgumentException(message),
    GestureAuthoringFailure {
    override val httpStatus: Int? = null
}

/** Network, protocol, or timeout failure (`IOException` subclass) during gesture authoring. */
class GestureAuthoringIoException(
    override val error: GestureAuthoringError,
    message: String,
    override val itemName: String? = null,
    override val httpStatus: Int? = null,
    override val detail: String? = null,
) : IOException(message),
    GestureAuthoringFailure

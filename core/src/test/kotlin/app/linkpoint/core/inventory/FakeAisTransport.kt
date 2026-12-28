package app.linkpoint.core.inventory

class FakeAisTransport(
    private val httpClient: (
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
    ) -> AisHttpResponse,
) : AisTransport {
    override suspend fun execute(
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
    ): AisHttpResponse {
        val response = httpClient(method, url, body, headers)
        if (response.statusCode == 405 || response.statusCode == 501) {
            throw AisCapabilityUnavailableException(
                statusCode = response.statusCode,
                message = "WebDAV verb $method unavailable or blocked by grid endpoint: HTTP ${response.statusCode}",
                headers = response.headers,
            )
        }
        if (response.statusCode !in 200..299) {
            throw AisHttpException(
                statusCode = response.statusCode,
                message = "AIS HTTP $method request failed with status code ${response.statusCode}",
                headers = response.headers,
                retryAfterMs = AisClient.parseRetryAfterMs(response.headers, System.currentTimeMillis()),
            )
        }
        return response
    }
}

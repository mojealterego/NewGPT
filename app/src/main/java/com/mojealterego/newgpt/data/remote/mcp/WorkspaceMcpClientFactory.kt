package com.mojealterego.newgpt.data.remote.mcp

import io.ktor.client.HttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Application-scoped factory. Credential retrieval remains owned by the caller,
 * so OAuth tokens never enter connector metadata or diagnostic logs.
 */
@Singleton
class WorkspaceMcpClientFactory @Inject constructor(
    private val httpClient: HttpClient
) {
    fun create(
        endpoint: String,
        accessToken: suspend () -> String?
    ): WorkspaceMcpClient = WorkspaceMcpClient(
        http = httpClient,
        endpoint = endpoint,
        accessToken = accessToken
    )
}

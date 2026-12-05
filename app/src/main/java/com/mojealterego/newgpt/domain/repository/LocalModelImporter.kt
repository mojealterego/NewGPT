package com.mojealterego.newgpt.domain.repository

/** Domain port for bringing a user-selected model into app-managed local storage. */
fun interface LocalModelImporter {
    /** Returns the absolute, app-owned filesystem path expected by the native inference engine. */
    suspend fun importModel(contentUri: String): String
}

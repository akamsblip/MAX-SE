package com.avenarius.app.ui

// Desktop file download isn't implemented yet (Android-only feature for now).
actual suspend fun downloadToDevice(
    url: String,
    fileName: String,
    mime: String,
    onProgress: ((Float) -> Unit)?,
): String? = null

actual suspend fun openDownloadedFile(
    reference: String,
    fileName: String,
): Boolean = false


// The E2EE file pipeline is Android-only; desktop cannot decrypt Signal attachments.
actual suspend fun saveMediaContentToDevice(
    content: com.avenarius.app.model.MediaContent,
    fileName: String,
    mime: String,
    onProgress: ((Float) -> Unit)?,
): String? = null

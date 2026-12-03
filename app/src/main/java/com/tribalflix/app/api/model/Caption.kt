package com.tribalflix.app.api.model

/**
 * One caption track of one resource.
 *
 * **Stage 1.** Moved verbatim from the transport file. The fields the later
 * stages add (`languageCode`, `resourceId`) arrive with the stage that
 * introduces them — `CaptionParser` in Stage 8.
 */
data class CaptionTrack(
    val language: String,
    val url: String,
    val size: Int
)

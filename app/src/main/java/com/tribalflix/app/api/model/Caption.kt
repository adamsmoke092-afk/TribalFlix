package com.tribalflix.app.api.model

/**
 * One caption track of one resource.
 *
 * **Stage 1.** Moved verbatim from the transport file.
 *
 * **Stage 3.** Two fields added, both **defaulted** (§5.3), so the
 * existing three-argument construction — the one the transport still
 * uses — compiles unchanged. The parser that fills them is Stage 8's.
 */
data class CaptionTrack(
    val language: String,
    val url: String,
    val size: Int,
    /** `lan`, when the API sent one. */
    val languageCode: String? = null,
    /** The playable resource this track belongs to. */
    val resourceId: String? = null
)

package com.tribalflix.app.api.parsing

import org.json.JSONObject

/**
 * Manifest-URL extraction from the signed CDN cookies.
 *
 * **Stage 1.** Moved verbatim out of the transport file — the decoding is
 * unchanged, byte for byte. The parsing layer owns it now (§4.1: the
 * transport retrieves, the parsing layer interprets).
 */

/** Extracts MPD URL from Edge-Cache signed cookie (urlprefix=...). */
fun extractEdgeCacheManifest(signCookie: String): String? {
    try {
        val part = signCookie
            .split("urlprefix=")[1]
            .split(";")[0]
            .split(":")[0]
        val pad = (4 - part.length % 4) % 4
        val norm = part.replace("-", "+").replace("_", "/") + "=".repeat(pad)
        val decUrl = String(java.util.Base64.getDecoder().decode(norm)).removeSuffix("*/")
        return if ("/dash/" in decUrl) "$decUrl/index.mpd" else null
    } catch (e: Exception) {
        return null
    }
}

/** Extracts MPD URL from CloudFront-Policy cookie. */
fun extractCloudFrontManifest(signCookie: String): String? {
    try {
        val part = signCookie
            .split("CloudFront-Policy=")[1]
            .split(";")[0]
            .trim()
        val pad = (4 - part.length % 4) % 4
        val norm = part.replace("-", "+").replace("_", "=").replace("~", "/") + "=".repeat(pad)
        val policy = JSONObject(String(java.util.Base64.getDecoder().decode(norm)))
        val resource = policy.optJSONArray("Statement")?.optJSONObject(0)?.optString("Resource", "") ?: ""
        return if ("/dash/" in resource) resource.removeSuffix("*/") + "/index.mpd" else null
    } catch (e: Exception) {
        return null
    }
}

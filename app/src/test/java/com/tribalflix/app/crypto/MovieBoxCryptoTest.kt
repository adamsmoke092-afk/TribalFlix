package com.tribalflix.app.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The crypto's safety net — the app's most fragile component finally has a
 * test (§14, Stage 3 step 4).
 *
 * Every assertion here is verifiable by hand: no expected value is a
 * hard-coded digest, so the test pins the **behaviour** (the shape, the
 * determinism, the truncation, the sorting, the decoding) rather than a
 * number that could not be re-derived.
 */
class MovieBoxCryptoTest {

    private val ts = 1_700_000_000_123L
    private val url = "https://api6.aoneroom.com/wefeed-mobile-bff/subject-api/get?subjectId=abc"

    // ---- the canonical string ---------------------------------------------

    @Test
    fun `the canonical string has seven lines in the documented order`() {
        val canonical = buildCanonicalString(
            "POST", "application/json", "application/json", url, """{"a":1}""", ts
        )
        val lines = canonical.split("\n")
        assertEquals(7, lines.size)
        assertEquals("POST", lines[0])
        assertEquals("application/json", lines[1])
        assertEquals("application/json", lines[2])
        assertEquals("7", lines[3])                 // the body length
        assertEquals(ts.toString(), lines[4])
        assertEquals(32, lines[5].length)           // the body's MD5, hex
        assertEquals("/wefeed-mobile-bff/subject-api/get?subjectId=abc", lines[6])
    }

    @Test
    fun `the method is upper-cased in the canonical string`() {
        val canonical = buildCanonicalString(
            "post", null, null, url, null, ts
        )
        assertEquals("POST", canonical.split("\n")[0])
        assertEquals("", canonical.split("\n")[1])
        assertEquals("", canonical.split("\n")[2])
    }

    @Test
    fun `a null body contributes no length and no hash`() {
        val canonical = buildCanonicalString("GET", null, null, url, null, ts)
        val lines = canonical.split("\n")
        assertEquals("", lines[3])
        assertEquals("", lines[5])
    }

    @Test
    fun `the body hash covers only the first 102400 bytes`() {
        // Two bodies that share their first 102400 bytes but differ after
        // it. Both have the SAME length, so the LENGTH line is identical —
        // and the HASH line is identical too, because the hash covers only
        // the first 102400 bytes. The bodies' own full-length digests
        // differ, which is what proves the truncation.
        val shared = "x".repeat(102_400)
        val a = buildCanonicalString("POST", null, null, url, shared + "a", ts)
        val b = buildCanonicalString("POST", null, null, url, shared + "b", ts)
        val aLines = a.split("\n")
        val bLines = b.split("\n")
        assertEquals(aLines[5], bLines[5])
        assertEquals(aLines[3], bLines[3])
        assertEquals((102_401).toString(), aLines[3])
        // The counter-proof: the FULL bodies are not what is hashed.
        assertTrue(md5(shared + "a") != md5(shared + "b"))
    }

    @Test
    fun `the query is sorted by key and percent-decoded`() {
        val canonical = buildCanonicalString(
            "GET", null, null,
            "https://api6.aoneroom.com/p?b=2&a=1&failUrl=https%3A%2F%2Fx%2Fy",
            null, ts
        )
        assertEquals(
            "/p?a=1&b=2&failUrl=https://x/y",
            canonical.split("\n")[6]
        )
    }

    @Test
    fun `a url with no query signs only its path`() {
        val canonical = buildCanonicalString(
            "GET", null, null, "https://api6.aoneroom.com/p", null, ts
        )
        assertEquals("/p", canonical.split("\n")[6])
    }

    // ---- the signature -----------------------------------------------------

    @Test
    fun `the signature has the documented shape`() {
        val signature = generateXTrSignature(
            "POST", "application/json", "application/json", url, """{"a":1}""", ts
        )
        val parts = signature.split("|")
        assertEquals(3, parts.size)
        assertEquals(ts.toString(), parts[0])
        assertEquals("2", parts[1])
        // The base64 of a 16-byte MD5 digest.
        assertEquals(24, parts[2].length)
        assertTrue(Base64.getDecoder().decode(parts[2]).size == 16)
    }

    @Test
    fun `the signature is deterministic and sensitive to every input`() {
        val base = generateXTrSignature(
            "POST", "application/json", "application/json", url, """{"a":1}""", ts
        )
        assertEquals(
            base,
            generateXTrSignature(
                "POST", "application/json", "application/json", url, """{"a":1}""", ts
            )
        )
        assertTrue(base != generateXTrSignature(
            "POST", "application/json", "application/json", url, """{"a":2}""", ts
        ))
        assertTrue(base != generateXTrSignature(
            "GET", "application/json", "application/json", url, """{"a":1}""", ts
        ))
        assertTrue(base != generateXTrSignature(
            "POST", "application/json", "application/json", url, """{"a":1}""", ts + 1
        ))
        // The PATH is signed, so a different path gives a different signature.
        assertTrue(base != generateXTrSignature(
            "POST", "application/json", "application/json",
            "https://api6.aoneroom.com/wefeed-mobile-bff/subject-api/get?subjectId=abd",
            """{"a":1}""", ts
        ))
        // The HOST is NOT signed: the canonical string is the path plus the
        // sorted query, which is what lets the 7-host pool fail over without
        // re-signing every request.
        assertEquals(base, generateXTrSignature(
            "POST", "application/json", "application/json",
            "https://api5.aoneroom.com/wefeed-mobile-bff/subject-api/get?subjectId=abc",
            """{"a":1}""", ts
        ))
    }

    @Test
    fun `the content type is signed as the exact string it is sent as`() {
        // The 407 saga: the signature must cover "application/json" — the
        // same 16 characters the request carries — and not the 31-character
        // "application/json; charset=utf-8".
        val signed = generateXTrSignature(
            "POST", "application/json", "application/json", url, """{"a":1}""", ts
        )
        val withCharset = generateXTrSignature(
            "POST", "application/json; charset=utf-8", "application/json; charset=utf-8",
            url, """{"a":1}""", ts
        )
        assertTrue(signed != withCharset)
    }

    // ---- the client token -------------------------------------------------

    @Test
    fun `the client token is the timestamp and a digest of its reversal`() {
        val token = generateXClientToken(ts)
        val parts = token.split(",")
        assertEquals(2, parts.size)
        assertEquals(ts.toString(), parts[0])
        assertEquals(32, parts[1].length)
        assertTrue(parts[1].all { it.isDigit() || it in 'a'..'f' })
    }

    @Test
    fun `the client token changes with the timestamp`() {
        assertTrue(generateXClientToken(ts) != generateXClientToken(ts + 1))
    }

    // ---- the client build -------------------------------------------------

    @Test
    fun `the client build stamp has the documented shape`() {
        val build = generateXClientBuild(ts)
        val stamp = build.substringBefore(".")
        // {seconds}{ms:03d}000{random 0-999}
        // The message is the FIRST argument: JUnit's Assert.assertTrue takes
        // (String message, boolean condition), so the trailing-lambda form
        // does not compile against it.
        assertTrue(
            "unexpected stamp: $stamp",
            stamp.matches(Regex("""\d{10}123000\d{1,3}"""))
        )
        assertEquals(32, build.substringAfterLast(".").length)
    }

    // ---- base64 -----------------------------------------------------------

    @Test
    fun `base64 round-trips and the url decoder repairs the padding`() {
        val text = "MovieBox?a=1&b=2"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        assertEquals(text, String(base64UrlDecode(encoded)))
        assertEquals(text, String(base64UrlDecode(Base64.getUrlEncoder().encodeToString(text.toByteArray()))))
    }

    @Test
    fun `the standard base64 helpers round-trip`() {
        val bytes = byteArrayOf(1, 2, 3, 4, 5)
        assertTrue(bytes.contentEquals(base64Decode(base64Encode(bytes))))
    }

    // ---- placeholder detection --------------------------------------------

    @Test
    fun `the known placeholder forms are detected`() {
        assertTrue(isPlaceholderUrl("https://cdn.example.com/notice.mp4"))
        assertTrue(isPlaceholderUrl("https://macdn.aoneroom.com/other/x.mp4"))
        assertFalse(isPlaceholderUrl("https://cdn.example.com/a.mp4"))
    }
}

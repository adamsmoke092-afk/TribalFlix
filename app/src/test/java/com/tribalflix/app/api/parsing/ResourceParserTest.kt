package com.tribalflix.app.api.parsing

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The per-entry rules of a direct-resource list: the resolution label, the
 * queryability rule, the codec chain and the link rule (§5.2, §8.3).
 *
 * **Stage 3.** Every case is built by **parsing JSON text**, so the
 * `JSONObject.NULL` sentinel and the numeric widths are the real parsed
 * values.
 */
class ResourceParserTest {

    private fun entry(resolutionJson: String): JSONObject =
        JSONObject("""{"resourceId":"r-1",$resolutionJson}""")

    // ---- the resolution-value table (§5.2) --------------------------------

    @Test
    fun `an absent resolution falls back to 1080`() {
        val e = JSONObject("""{"resourceId":"r-1"}""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `an explicit JSON null resolution falls back to 1080`() {
        val e = entry(""""resolution":null""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a zero resolution falls back to 1080`() {
        val e = entry(""""resolution":0""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a floating zero resolution falls back to 1080`() {
        val e = entry(""""resolution":0.0""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a negative zero resolution falls back to 1080`() {
        val e = entry(""""resolution":-0.0""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `an empty resolution falls back to 1080`() {
        // The value is the EMPTY STRING. It is written as an escaped
        // literal because the raw-string form would end the fragment
        // before the value's closing quote and produce invalid JSON
        // ({"resourceId":"r-1","resolution":}).
        val e = entry("\"resolution\":\"\"")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a false resolution falls back to 1080`() {
        val e = entry(""""resolution":false""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a true resolution is not falsy and is shown verbatim`() {
        val e = entry(""""resolution":true""")
        assertEquals("true", resolutionLabel(e))
        assertNull(resolutionIntegral(e))
    }

    @Test
    fun `an integer resolution gets the p suffix`() {
        val e = entry(""""resolution":1080""")
        assertEquals("1080p", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a numeric string resolution is shown verbatim but still queryable`() {
        val e = entry(""""resolution":"1080"""")
        assertEquals("1080", resolutionLabel(e))
        assertEquals(1080, resolutionIntegral(e))
    }

    @Test
    fun `a resolution string with the p suffix is shown verbatim and is not integral`() {
        val e = entry(""""resolution":"1080p"""")
        assertEquals("1080p", resolutionLabel(e))
        assertNull(resolutionIntegral(e))
    }

    @Test
    fun `a non-numeric resolution is shown verbatim and is not integral`() {
        val e = entry(""""resolution":"HD"""")
        assertEquals("HD", resolutionLabel(e))
        assertNull(resolutionIntegral(e))
    }

    @Test
    fun `a floating resolution is shown verbatim and is not integral`() {
        val e = entry(""""resolution":1080.0""")
        assertEquals("1080.0", resolutionLabel(e))
        assertNull(resolutionIntegral(e))
    }

    @Test
    fun `display and queryability are separate concepts`() {
        // "1080" is displayed WITHOUT the suffix and IS queryable;
        // "1080p" is displayed verbatim and is NOT.
        val numericString = entry(""""resolution":"1080"""")
        assertEquals("1080", resolutionLabel(numericString))
        assertEquals(1080, resolutionIntegral(numericString))

        val suffixed = entry(""""resolution":"1080p"""")
        assertEquals("1080p", resolutionLabel(suffixed))
        assertNull(resolutionIntegral(suffixed))
    }

    // ---- the codec chain (§8.3) -------------------------------------------

    @Test
    fun `codecName wins over codec`() {
        val e = JSONObject("""{"codecName":"avc1","codec":"h264"}""")
        assertEquals("avc1", codecOf(e))
    }

    @Test
    fun `a falsy codecName falls through to codec`() {
        assertEquals("h264", codecOf(JSONObject("""{"codecName":"","codec":"h264"}""")))
        assertEquals("h264", codecOf(JSONObject("""{"codecName":null,"codec":"h264"}""")))
        assertEquals("h264", codecOf(JSONObject("""{"codecName":0,"codec":"h264"}""")))
    }

    @Test
    fun `a falsy codec and codecName fall through to h264`() {
        assertEquals("h264", codecOf(JSONObject("""{}""")))
        assertEquals("h264", codecOf(JSONObject("""{"codecName":null,"codec":null}""")))
        assertEquals("h264", codecOf(JSONObject("""{"codecName":"","codec":""}""")))
    }

    @Test
    fun `a container codec is not silently stringified`() {
        assertNull(codecOf(JSONObject("""{"codecName":{"a":1}}""")))
        assertNull(codecOf(JSONObject("""{"codecName":[1]}""")))
    }

    @Test
    fun `a numeric codec produces its canonical text`() {
        assertEquals("1234", codecOf(JSONObject("""{"codecName":1234}""")))
        // A float is rendered in its canonical plain text, the same rule the
        // identifier key uses.
        assertEquals("1234", codecOf(JSONObject("""{"codecName":1234.0}""")))
        assertEquals("1234.5", codecOf(JSONObject("""{"codecName":1234.5}""")))
    }

    // ---- the link rule (§7.5.1) -------------------------------------------

    @Test
    fun `the primary link is used when it is a non-blank string`() {
        assertEquals(
            "https://cdn.example.com/a.mp4",
            linkOf(JSONObject("""{"resourceLink":"https://cdn.example.com/a.mp4"}"""))
        )
    }

    @Test
    fun `the fallback url is used when the primary is absent null empty or blank`() {
        assertEquals(
            "https://cdn.example.com/b.mp4",
            linkOf(JSONObject("""{"url":"https://cdn.example.com/b.mp4"}"""))
        )
        assertEquals(
            "https://cdn.example.com/b.mp4",
            linkOf(JSONObject("""{"resourceLink":null,"url":"https://cdn.example.com/b.mp4"}"""))
        )
        assertEquals(
            "https://cdn.example.com/b.mp4",
            linkOf(JSONObject("""{"resourceLink":"","url":"https://cdn.example.com/b.mp4"}"""))
        )
        assertEquals(
            "https://cdn.example.com/b.mp4",
            linkOf(JSONObject("""{"resourceLink":"   ","url":"https://cdn.example.com/b.mp4"}"""))
        )
    }

    @Test
    fun `a placeholder primary is kept so recovery can use it`() {
        assertEquals(
            "https://cdn.example.com/notice.mp4",
            linkOf(JSONObject("""{"resourceLink":"https://cdn.example.com/notice.mp4","url":"https://cdn.example.com/b.mp4"}"""))
        )
    }

    @Test
    fun `no link at all is blank`() {
        assertEquals("", linkOf(JSONObject("""{}""")))
        assertEquals("", linkOf(JSONObject("""{"resourceLink":null}""")))
        assertEquals("", linkOf(JSONObject("""{"resourceLink":"","url":""}""")))
    }

    // ---- placeholder detection --------------------------------------------

    @Test
    fun `the known placeholder forms are detected`() {
        assertEquals(true, isPlaceholderLink("https://cdn.example.com/notice.mp4"))
        assertEquals(true, isPlaceholderLink("https://macdn.aoneroom.com/other/x.mp4"))
        assertEquals(false, isPlaceholderLink("https://cdn.example.com/a.mp4"))
    }
}

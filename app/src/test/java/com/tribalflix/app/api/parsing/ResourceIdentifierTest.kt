package com.tribalflix.app.api.parsing

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The one identifier rule (§7.4.1) — the rule every stage shares.
 *
 * **Stage 3.** Every case is built by **parsing JSON text**, so the
 * `JSONObject.NULL` sentinel, the numeric widths and the containers are
 * the real parsed values rather than hand-made Kotlin ones.
 */
class ResourceIdentifierTest {

    private fun entry(json: String): JSONObject = JSONObject(json)

    // ---- precedence (§13.2.1 case 10) ---------------------------------------

    @Test
    fun `a usable resourceId wins over id`() {
        val e = entry("""{"resourceId":"456","id":"789"}""")
        assertEquals("456", usableResourceKey(e))
    }

    @Test
    fun `a usable id is used when resourceId is absent`() {
        val e = entry("""{"id":"789"}""")
        assertEquals("789", usableResourceKey(e))
    }

    // ---- every falsy representation falls through (§13.2.1 case 13) -------

    @Test
    fun `an explicit JSON null resourceId falls through to id`() {
        val e = entry("""{"resourceId":null,"id":"789"}""")
        assertEquals("789", usableResourceKey(e))
    }

    @Test
    fun `a zero resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":0,"id":"789"}""")))
    }

    @Test
    fun `a floating zero resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":0.0,"id":"789"}""")))
    }

    @Test
    fun `a negative zero resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":-0.0,"id":"789"}""")))
    }

    @Test
    fun `a false resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":false,"id":"789"}""")))
    }

    @Test
    fun `an empty resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":"","id":"789"}""")))
    }

    @Test
    fun `an absent resourceId falls through to id`() {
        assertEquals("789", usableResourceKey(entry("""{"id":"789"}""")))
    }

    // ---- no usable identifier at all (§13.2.1 case 14) --------------------

    @Test
    fun `both identifiers unusable yields no usable identifier`() {
        assertNull(usableResourceKey(entry("""{}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":null}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":0,"id":0}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":"","id":""}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":false,"id":false}""")))
    }

    @Test
    fun `the same falsy set on id yields no usable identifier`() {
        assertNull(usableResourceKey(entry("""{"id":null}""")))
        assertNull(usableResourceKey(entry("""{"id":0}""")))
        assertNull(usableResourceKey(entry("""{"id":0.0}""")))
        assertNull(usableResourceKey(entry("""{"id":-0.0}""")))
        assertNull(usableResourceKey(entry("""{"id":false}""")))
        assertNull(usableResourceKey(entry("""{"id":""}""")))
    }

    // ---- containers are never identifiers (§13.2.1 case 19) ----------------

    @Test
    fun `an empty object identifier is rejected`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":{},"id":"789"}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":{}}""")))
    }

    @Test
    fun `a non-empty object identifier is rejected`() {
        // Python's truthiness would make this TRUTHY, and the reference
        // would stringify it ("{'a': 1}") and use it as the key. The app
        // rejects it — a stated divergence (§7.4.1.1).
        assertEquals("789", usableResourceKey(entry("""{"resourceId":{"a":1},"id":"789"}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":{"a":1}}""")))
    }

    @Test
    fun `an empty array identifier is rejected`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":[],"id":"789"}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":[]}""")))
    }

    @Test
    fun `a non-empty array identifier is rejected`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":[1],"id":"789"}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":[1]}""")))
    }

    @Test
    fun `a boolean identifier is rejected in both positions`() {
        assertEquals("789", usableResourceKey(entry("""{"resourceId":true,"id":"789"}""")))
        assertNull(usableResourceKey(entry("""{"resourceId":true}""")))
        assertNull(usableResourceKey(entry("""{"id":true}""")))
    }

    // ---- the JSON null sentinel is never stringified -----------------------

    @Test
    fun `the JSON null sentinel never becomes the string null`() {
        val e = entry("""{"resourceId":null,"id":null}""")
        assertNull(usableResourceKey(e))
        // The sentinel really is the sentinel, not a Kotlin null.
        assertEquals(JSONObject.NULL, e.opt("resourceId"))
    }

    // ---- the canonical key text -------------------------------------------

    @Test
    fun `numeric identifiers use their canonical plain text`() {
        assertEquals("1080", usableResourceKey(entry("""{"resourceId":1080}""")))
        assertEquals("1080", usableResourceKey(entry("""{"resourceId":1080.0}""")))
        assertEquals("1080.5", usableResourceKey(entry("""{"resourceId":1080.5}""")))
        assertEquals("-1080", usableResourceKey(entry("""{"resourceId":-1080}""")))
    }

    @Test
    fun `string identifiers are verbatim and never trimmed`() {
        assertEquals("abc", usableResourceKey(entry("""{"resourceId":"abc"}""")))
        assertEquals("  ", usableResourceKey(entry("""{"resourceId":"  "}""")))
        assertEquals("1080", usableResourceKey(entry("""{"resourceId":"1080"}""")))
    }

    @Test
    fun `a large numeric identifier keeps every digit`() {
        assertEquals(
            "6391474290696802080",
            usableResourceKey(entry("""{"resourceId":6391474290696802080}"""))
        )
    }

    // ---- the helper itself ------------------------------------------------

    @Test
    fun `the truthiness helper matches the contract`() {
        assertEquals(false, isUsableIdentifierValue(JSONObject.NULL))
        assertEquals(false, isUsableIdentifierValue(null))
        assertEquals(false, isUsableIdentifierValue(""))
        assertEquals(false, isUsableIdentifierValue(false))
        assertEquals(false, isUsableIdentifierValue(true))
        assertEquals(false, isUsableIdentifierValue(0))
        assertEquals(false, isUsableIdentifierValue(0.0))
        assertEquals(false, isUsableIdentifierValue(-0.0))
        assertEquals(false, isUsableIdentifierValue(JSONObject()))
        // A JSON ARRAY value — built with JSONArray, because JSONObject's
        // text constructor only accepts an object and throws on an array.
        assertEquals(false, isUsableIdentifierValue(JSONArray("""[1]""")))
        assertEquals(true, isUsableIdentifierValue("abc"))
        assertEquals(true, isUsableIdentifierValue("  "))
        assertEquals(true, isUsableIdentifierValue(1080))
        assertEquals(true, isUsableIdentifierValue(1080.5))
    }
}

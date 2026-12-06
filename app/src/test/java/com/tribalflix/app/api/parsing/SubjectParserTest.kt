package com.tribalflix.app.api.parsing

import com.tribalflix.app.JsonFixture
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The subject rules, over the committed synthetic fixtures.
 *
 * **Stage 5.** No network, no live API, no credentials — every case reads a
 * fixture from the test classpath (or builds a body in memory) and asserts
 * the resulting model **values**, never merely that parsing did not throw.
 *
 * The cases map onto §13.2's `SubjectParserTest` row: the normal envelope,
 * the `list` fallback, every field-name fallback, the details envelope and
 * the bare details body, the duration conversion, the genres in both
 * shapes, and the malformed/absent collections.
 */
class SubjectParserTest {

    private fun fixture(name: String): JSONObject = JsonFixture.obj(name)

    // ---- 1 — the normal results envelope ----------------------------------

    @Test
    fun `the normal results envelope is parsed`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals(3, subjects.size)
        val first = subjects[0]
        assertEquals("syn-search-1", first.subjectId)
        assertEquals("Search Result One", first.title)
        assertEquals(1, first.subjectType)
        assertEquals(3, first.seriesSeasonCount)
    }

    @Test
    fun `the results envelope wins over the list fallback`() {
        // Both collections in one body: the reference returns the results
        // subjects and NEVER concatenates the two.
        val body = JSONObject(
            """
            {
              "results": [ { "subjects": [ { "subjectId": "from-results" } ] } ],
              "list": [ { "subjectId": "from-list" } ]
            }
            """.trimIndent()
        )

        val subjects = SubjectParser.parseSearchResults(body)

        assertEquals(1, subjects.size)
        assertEquals("from-results", subjects.single().subjectId)
    }

    // ---- 2 — the list fallback ---------------------------------------------

    @Test
    fun `the list fallback is parsed when the results shape is unusable`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_list_fallback.json"))

        assertEquals(2, subjects.size)
        assertEquals("syn-list-1", subjects[0].subjectId)
        assertEquals("List Result One", subjects[0].title)
        assertEquals("syn-list-2", subjects[1].subjectId)
        assertEquals("List Result Two", subjects[1].title)
    }

    @Test
    fun `the list fallback is used when the results array is empty`() {
        val body = JSONObject(
            """
            {
              "results": [],
              "list": [ { "subjectId": "from-list" } ]
            }
            """.trimIndent()
        )

        val subjects = SubjectParser.parseSearchResults(body)

        assertEquals(1, subjects.size)
        assertEquals("from-list", subjects.single().subjectId)
    }

    // ---- 3 — title → name --------------------------------------------------

    @Test
    fun `the name is the title fallback`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        // The second subject carries `name`, not `title`.
        assertEquals("Search Result Two", subjects[1].title)
    }

    // ---- 4 — cover.url -----------------------------------------------------

    @Test
    fun `the poster comes from the nested cover url`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals("https://cdn.example.com/poster/search-1.jpg", subjects[0].posterUrl)
    }

    @Test
    fun `a cover that is not an object is never used as a url`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "cover": "https://cdn.example.com/flat.jpg" }""")

        val summary = SubjectParser.parseSummary(subject)

        // `cover` is an object in the API. A string where the object belongs
        // contributes nothing, and no flat fallback exists here.
        assertNull(summary.posterUrl)
    }

    // ---- 5 — the flat poster fallbacks -------------------------------------

    @Test
    fun `the poster falls back to poster and then posterUrl`() {
        val poster = JSONObject("""{ "subjectId": "s-1", "poster": "https://cdn.example.com/p.jpg" }""")
        val posterUrl = JSONObject("""{ "subjectId": "s-2", "posterUrl": "https://cdn.example.com/q.jpg" }""")

        assertEquals("https://cdn.example.com/p.jpg", SubjectParser.parseSummary(poster).posterUrl)
        assertEquals("https://cdn.example.com/q.jpg", SubjectParser.parseSummary(posterUrl).posterUrl)
    }

    // ---- 6 — releaseDate → year --------------------------------------------

    @Test
    fun `the year is the first four characters of the release date`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals(2021, subjects[0].year)
        // The second subject carries a plain `year`.
        assertEquals(1999, subjects[1].year)
    }

    @Test
    fun `a release date that is not a year leaves the subject without one`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "releaseDate": "unknown" }""")

        assertNull(SubjectParser.parseSummary(subject).year)
    }

    // ---- 7 — imdbRatingValue → rating --------------------------------------

    @Test
    fun `the rating comes from the imdb rating value`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals(8.2, subjects[0].rating!!, 0.0001)
        // The second subject carries a plain `rating`.
        assertEquals(6.1, subjects[1].rating!!, 0.0001)
    }

    @Test
    fun `an invalid rating stays null instead of becoming zero`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "imdbRatingValue": "not a number" }""")

        assertNull(SubjectParser.parseSummary(subject).rating)
    }

    @Test
    fun `a non-finite rating is rejected`() {
        val nan = SubjectParser.parseSummary(JSONObject("""{ "subjectId": "s-1", "imdbRatingValue": "NaN" }"""))
        val infinity = SubjectParser.parseSummary(JSONObject("""{ "subjectId": "s-1", "imdbRatingValue": "Infinity" }"""))
        val negativeInfinity = SubjectParser.parseSummary(JSONObject("""{ "subjectId": "s-1", "imdbRatingValue": "-Infinity" }"""))

        // org.json refuses to put a raw NaN or infinity into a JSONObject,
        // so the text form is the reachable one — and it is exactly the
        // form a lenient parser would have let through.
        assertNull(nan.rating)
        assertNull(infinity.rating)
        assertNull(negativeInfinity.rating)
    }

    @Test
    fun `a fractional integer field is rejected instead of truncated`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "subjectType": 2.5, "seNum": 3.7 }""")

        val summary = SubjectParser.parseSummary(subject)

        // Neither field is an integer, so neither is invented: the type
        // falls through to its documented default and the season count is
        // null — never 2 and never 3.
        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    @Test
    fun `a fractional numeric string is rejected instead of truncated`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "subjectType": "2.5", "seNum": "3.7" }""")

        val summary = SubjectParser.parseSummary(subject)

        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    @Test
    fun `an out-of-range integer field is rejected instead of wrapped`() {
        val subject = JSONObject(
            """{ "subjectId": "s-1", "subjectType": 3000000000, "seNum": 99999999999 }"""
        )

        val summary = SubjectParser.parseSummary(subject)

        // Both values are wider than an Int. Wrapping them would produce
        // negative numbers; they are rejected instead.
        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    @Test
    fun `an out-of-range duration is rejected instead of wrapped`() {
        val details = SubjectParser.parseDetails(
            JSONObject("""{ "subjectId": "s-1", "duration": 99999999999999999999999 }""")
        )

        assertNull(details.durationSeconds)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `a duration whose minutes do not fit yields no minutes`() {
        val details = SubjectParser.parseDetails(
            JSONObject("""{ "subjectId": "s-1", "duration": 9223372036854775807 }""")
        )

        // The seconds fit a Long, but the minutes do not fit an Int — the
        // minutes are null, not a wrapped number.
        assertEquals(9223372036854775807L, details.durationSeconds!!)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `values that conform to the declared types are preserved exactly`() {
        val subject = JSONObject(
            """{ "subjectId": "s-1", "subjectType": 2, "seNum": 3, "imdbRatingValue": 8.2 }"""
        )

        val summary = SubjectParser.parseSummary(subject)

        assertEquals(2, summary.subjectType)
        assertEquals(3, summary.seriesSeasonCount)
        assertEquals(8.2, summary.rating!!, 0.0001)
    }

    @Test
    fun `a decimal-form number is not an integer field value`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "subjectType": 2.0, "seNum": 3.0 }""")

        val summary = SubjectParser.parseSummary(subject)

        // The plan's integral rule (§5.2) is textual: "a JSON float is not a
        // JSON integer", so `2.0` is NOT integral and `1080.0` is not
        // integral either. Here the TEST parser hands over a BigDecimal; on
        // Android the same token is a Double — both are rejected, so the
        // two parsers agree.
        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    // ---- THE ANDROID NUMERIC BEHAVIOUR ----------------------------------

    /*
     * **No JVM unit test can execute Android's parser.** The unit-test
     * classpath carries `org.json:json` (testImplementation only), which
     * SHADOWS the platform's org.json — and the platform's own org.json is
     * a stub in a JVM unit test. So these cases do NOT run Android's
     * `JSONTokener`; they hand `SubjectParser` the exact **type Android
     * supplies** for a token and assert what it does with it.
     *
     * The two parsers map a token to DIFFERENT runtime types:
     *
     *   token                     | Android (platform) | JVM test parser
     *   --------------------------|--------------------|-------------------
     *   `2`                       | Integer            | Integer
     *   `2147483648`              | Long               | Long
     *   `2.0`                     | Double             | BigDecimal
     *   `2.0000000000000001`      | Double (ROUNDED)   | BigDecimal (exact)
     *   `99999999999999999999999` | Double (finite)    | BigInteger
     *
     * The rule is built so that the difference cannot change an OUTCOME:
     * an integer-form token is accepted on both — and rejected by the Int
     * fields on both when it does not fit an Int — a decimal-form token is
     * rejected on both, and an oversized token is rejected on both.
     */

    @Test
    fun `the test json parser keeps the number text that android loses`() {
        // org.json:json — the TEST classpath — parses a decimal-form token
        // as a BigDecimal, so the exact source number survives HERE.
        // Android's platform JSONTokener parses the same token as a Double
        // and rounds it. This test pins the difference, so the JVM suite is
        // never read as proof of the Android parser's behaviour.
        val value = JSONObject("""{ "v": 2.0000000000000001 }""").opt("v")

        assertTrue("the test parser must hand over a BigDecimal", value is BigDecimal)
        assertEquals("2.0000000000000001", value.toString())
    }

    @Test
    fun `the test json parser maps the integer tokens as documented`() {
        // The JVM column of the mapping table above, asserted rather than
        // assumed: the test classpath's org.json decides the runtime type,
        // and this test fails loudly if that ever changes.
        val body = JSONObject(
            """
            {
              "small": 2,
              "big": 2147483648,
              "decimal": 2.0,
              "precise": 2.0000000000000001,
              "huge": 99999999999999999999999
            }
            """.trimIndent()
        )

        assertTrue("2 must arrive as an Integer", body.opt("small") is Int)
        assertTrue("2147483648 must arrive as a Long", body.opt("big") is Long)
        assertTrue("2.0 must arrive as a BigDecimal", body.opt("decimal") is BigDecimal)
        assertTrue("2.0000000000000001 must arrive as a BigDecimal", body.opt("precise") is BigDecimal)
        assertTrue("99999999999999999999999 must arrive as a BigInteger", body.opt("huge") is BigInteger)
    }

    @Test
    fun `an integer field rejects the double android supplies for a decimal token`() {
        // What Android's JSONTokener hands over for EVERY decimal-form
        // token: a Double. The body is built with that Number type, because
        // a JVM unit test cannot run the platform tokenizer.
        val subject = JSONObject("""{ "subjectId": "s-1" }""")
        subject.put("subjectType", 2.0)
        subject.put("seNum", 3.0)

        val summary = SubjectParser.parseSummary(subject)

        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    @Test
    fun `a duration rejects the double android supplies for a decimal token`() {
        val body = JSONObject("""{ "subjectId": "s-1" }""")
        body.put("duration", 2.0)

        val details = SubjectParser.parseDetails(body)

        assertNull(details.durationSeconds)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `the precision loss example is never accepted as an integer`() {
        // "2.0000000000000001" is NOT an integer. Android rounds it to the
        // Double 2.0 before SubjectParser ever sees it, so accepting that
        // Double would claim an exactness the wire never carried.
        //
        // The BigDecimal below is what the TEST parser produces for the
        // same token; the Double is what Android produces. Both are
        // rejected, so the two parsers agree.
        val exact = SubjectParser.parseSummary(
            JSONObject("""{ "subjectId": "s-1", "subjectType": 2.0000000000000001 }""")
        )
        assertEquals(1, exact.subjectType)

        val rounded = JSONObject("""{ "subjectId": "s-1" }""")
        rounded.put("subjectType", 2.0)
        assertEquals(1, SubjectParser.parseSummary(rounded).subjectType)
    }

    @Test
    fun `an integer-form number is accepted on both parsers`() {
        // The integer-form token is the one both parsers agree on, and a
        // token that fits inside an Int arrives as an **Integer** on both.
        val integer = SubjectParser.parseSummary(
            JSONObject("""{ "subjectId": "s-1", "subjectType": 2, "seNum": 3 }""")
        )
        assertEquals(2, integer.subjectType)
        assertEquals(3, integer.seriesSeasonCount)

        val android = JSONObject("""{ "subjectId": "s-1" }""")
        android.put("subjectType", 2)
        android.put("seNum", 3)
        val parsed = SubjectParser.parseSummary(android)
        assertEquals(2, parsed.subjectType)
        assertEquals(3, parsed.seriesSeasonCount)
    }

    @Test
    fun `an oversized integer is rejected on both parsers`() {
        // The JVM parser keeps the token as a BigInteger.
        val jvm = JSONObject("""{ "subjectId": "s-1", "subjectType": 99999999999999999999999 }""")
        assertTrue("the token must arrive as a BigInteger", jvm.opt("subjectType") is BigInteger)
        assertEquals(1, SubjectParser.parseSummary(jvm).subjectType)

        // Android's platform parser hands the same token over as a finite
        // Double — the rounded value — and a Double is not an
        // integer-form number, so it is rejected too.
        val android = JSONObject("""{ "subjectId": "s-1" }""")
        val androidRounded = "99999999999999999999999".toDouble()
        android.put("subjectType", androidRounded)
        android.put("duration", androidRounded)

        val summary = SubjectParser.parseSummary(android)
        val details = SubjectParser.parseDetails(android)

        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
        assertNull(details.durationSeconds)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `an android long is rejected by an int field and accepted by a duration`() {
        // 2147483648 is one past Int.MAX_VALUE. It is an integer-form
        // token, so it arrives as a **Long** on both parsers — but it does
        // not fit an Int.
        val body = JSONObject("""{ "subjectId": "s-1" }""")
        body.put("subjectType", 2147483648L)
        body.put("seNum", 2147483648L)
        body.put("duration", 2147483648L)

        val summary = SubjectParser.parseSummary(body)
        val details = SubjectParser.parseDetails(body)

        // The Int fields reject it — it does not fit an Int.
        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)

        // The Long duration accepts it, and the minutes are derived from
        // the accepted seconds.
        assertEquals(2147483648L, details.durationSeconds!!)
        assertEquals(35791394, details.durationMinutes!!)
    }

    // ---- THE INTEGER-STRING GRAMMAR ---------------------------------------

    @Test
    fun `an integer string accepts a run of digits`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "subjectType": "2", "seNum": "3" }""")

        val summary = SubjectParser.parseSummary(subject)

        assertEquals(2, summary.subjectType)
        assertEquals(3, summary.seriesSeasonCount)
    }

    @Test
    fun `an integer string rejects every non-digit form`() {
        val rejected = listOf("+2", "-2", " 2 ", "2 ", "", "2.5", "two", "2,0", "0x2")

        rejected.forEach { text ->
            val subject = JSONObject("""{ "subjectId": "s-1" }""")
            subject.put("subjectType", text)
            subject.put("seNum", text)

            val summary = SubjectParser.parseSummary(subject)

            assertEquals("subjectType must reject \"$text\"", 1, summary.subjectType)
            assertNull("seNum must reject \"$text\"", summary.seriesSeasonCount)
        }
    }

    @Test
    fun `a zero string and a leading-zero string are accepted`() {
        val subject = JSONObject("""{ "subjectId": "s-1" }""")
        subject.put("subjectType", "0")
        subject.put("seNum", "007")

        val summary = SubjectParser.parseSummary(subject)

        // "0" is a digit string, and leading zeros are digits too.
        assertEquals(0, summary.subjectType)
        assertEquals(7, summary.seriesSeasonCount)
    }

    @Test
    fun `a duration string accepts a run of digits`() {
        val seconds = SubjectParser.parseDetails(
            JSONObject("""{ "subjectId": "s-1", "duration": "7200" }""")
        )
        assertEquals(7200L, seconds.durationSeconds!!)
        assertEquals(120, seconds.durationMinutes!!)

        val zero = SubjectParser.parseDetails(
            JSONObject("""{ "subjectId": "s-1", "duration": "0" }""")
        )
        assertEquals(0L, zero.durationSeconds!!)
        assertEquals(0, zero.durationMinutes!!)
    }

    @Test
    fun `a duration string rejects every non-digit form`() {
        val rejected = listOf("+2", "-2", " 2 ", "2 ", "", "2.5", "7200.0")

        rejected.forEach { text ->
            val body = JSONObject("""{ "subjectId": "s-1" }""")
            body.put("duration", text)

            val details = SubjectParser.parseDetails(body)

            assertNull("duration must reject \"$text\"", details.durationSeconds)
            assertNull("duration must reject \"$text\"", details.durationMinutes)
        }
    }

    @Test
    fun `an integer string too long for the field is rejected not wrapped`() {
        val subject = JSONObject("""{ "subjectId": "s-1" }""")
        subject.put("subjectType", "3000000000")
        subject.put("seNum", "99999999999")

        val summary = SubjectParser.parseSummary(subject)

        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    // ---- NEGATIVE NUMBERS -------------------------------------------------

    @Test
    fun `an integer field rejects a negative number of every type`() {
        val negatives = listOf(
            -2,                              // Int
            -2L,                             // Long
            BigInteger.valueOf(-2)           // BigInteger
        )

        negatives.forEach { value ->
            val subject = JSONObject("""{ "subjectId": "s-1" }""")
            subject.put("subjectType", value)
            subject.put("seNum", value)

            val summary = SubjectParser.parseSummary(subject)

            assertEquals("subjectType must reject $value", 1, summary.subjectType)
            assertNull("seNum must reject $value", summary.seriesSeasonCount)
        }
    }

    @Test
    fun `an integer field rejects a negative numeric string`() {
        val subject = JSONObject("""{ "subjectId": "s-1" }""")
        subject.put("subjectType", "-2")
        subject.put("seNum", "-2")

        val summary = SubjectParser.parseSummary(subject)

        // The digit grammar rejects the sign before the value is even read.
        assertEquals(1, summary.subjectType)
        assertNull(summary.seriesSeasonCount)
    }

    @Test
    fun `a duration rejects a negative number of every type`() {
        val negatives = listOf(
            -2,                              // Int
            -2L,                             // Long
            BigInteger.valueOf(-2),          // BigInteger
            "-2"                             // a digit string with a sign
        )

        negatives.forEach { value ->
            val body = JSONObject("""{ "subjectId": "s-1" }""")
            body.put("duration", value)

            val details = SubjectParser.parseDetails(body)

            assertNull("duration must reject $value", details.durationSeconds)
            assertNull("duration must reject $value", details.durationMinutes)
        }
    }

    @Test
    fun `zero keeps its existing handling in every numeric form`() {
        // A NUMERIC zero is falsy in the subject-type chain — the
        // reference's `or` chain treats 0 as absent — so it still falls
        // through to the documented default of 1. The sign check does not
        // change that.
        val numeric = JSONObject("""{ "subjectId": "s-1" }""")
        numeric.put("subjectType", 0)
        numeric.put("seNum", 0)
        val numericSummary = SubjectParser.parseSummary(numeric)
        assertEquals(1, numericSummary.subjectType)
        assertNull(numericSummary.seriesSeasonCount)

        // A digit-string zero is not falsy, so it is kept.
        val text = JSONObject("""{ "subjectId": "s-1" }""")
        text.put("subjectType", "0")
        text.put("seNum", "0")
        val textSummary = SubjectParser.parseSummary(text)
        assertEquals(0, textSummary.subjectType)
        assertEquals(0, textSummary.seriesSeasonCount)

        // A duration of zero is a MEASUREMENT: it is kept, as a number and
        // as a digit string, and the minutes are derived from it.
        val number = JSONObject("""{ "subjectId": "s-1" }""")
        number.put("duration", 0L)
        val seconds = SubjectParser.parseDetails(number)
        assertEquals(0L, seconds.durationSeconds!!)
        assertEquals(0, seconds.durationMinutes!!)

        val big = JSONObject("""{ "subjectId": "s-1" }""")
        big.put("duration", BigInteger.ZERO)
        val bigSeconds = SubjectParser.parseDetails(big)
        assertEquals(0L, bigSeconds.durationSeconds!!)
        assertEquals(0, bigSeconds.durationMinutes!!)
    }

    // ---- 8 — subjectType → stype -------------------------------------------

    @Test
    fun `the subject type falls back to stype and then to one`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals(1, subjects[0].subjectType)
        assertEquals(2, subjects[1].subjectType)
        // The third subject carries neither.
        assertEquals(1, subjects[2].subjectType)
    }

    // ---- 9 — seNum → season ------------------------------------------------

    @Test
    fun `the season count falls back to season`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))

        assertEquals(3, subjects[0].seriesSeasonCount)
        assertEquals(2, subjects[1].seriesSeasonCount)
        assertNull(subjects[2].seriesSeasonCount)
    }

    // ---- 10 — missing optional fields ---------------------------------------

    @Test
    fun `a subject with only an id keeps its optional fields null`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))
        val bare = subjects[2]

        assertEquals("syn-search-3", bare.subjectId)
        assertNull(bare.title)
        assertNull(bare.posterUrl)
        assertNull(bare.year)
        assertNull(bare.rating)
        assertNull(bare.seriesSeasonCount)
        // The type still has its documented default.
        assertEquals(1, bare.subjectType)
    }

    // ---- 11 — the raw subject survives --------------------------------------

    @Test
    fun `the raw subject is preserved whole`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_results_v2.json"))
        val raw = subjects[0].raw

        assertNotNull(raw)
        assertEquals("syn-search-1", raw!!.optString("subjectId"))
        // The nested object the model does not name survives too.
        assertEquals("Example Studio", raw.optJSONObject("studio")?.optString("name"))
    }

    // ---- 12 — the details envelope ------------------------------------------

    @Test
    fun `the details envelope is parsed from the nested subject`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_movie.json"))

        assertEquals("sub-1", details.subjectId)
        assertEquals("Baseline Movie", details.title)
        assertEquals("https://cdn.example.com/poster.jpg", details.posterUrl)
        assertEquals(2020, details.year)
        assertEquals(7.5, details.rating!!, 0.0001)
        assertEquals(1, details.subjectType)
    }

    // ---- 13 — a details body without the envelope ----------------------------

    @Test
    fun `a details body without a subject is parsed as the subject`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_series.json"))

        assertEquals("sub-series-1", details.subjectId)
        assertEquals("Baseline Series", details.title)
        assertEquals(2, details.subjectType)
        assertEquals(2016, details.year)
    }

    @Test
    fun `the raw details are the inner subject, not the envelope`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_movie.json"))

        // The envelope's `subject` is the raw subject.
        assertEquals("sub-1", details.raw.optString("subjectId"))
        assertEquals("Baseline Movie", details.raw.optString("title"))
    }

    // ---- 14 — description → synopsis ------------------------------------------

    @Test
    fun `the synopsis comes from the description`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_movie.json"))

        assertEquals("A synthetic subject used by the Stage 1 baseline test.", details.synopsis)
    }

    // ---- 15 — the intro fallback ----------------------------------------------

    @Test
    fun `the intro is the synopsis fallback`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_series.json"))

        assertEquals("A synthetic series used by the Stage 5 parser tests.", details.synopsis)
    }

    // ---- 16 — duration seconds → minutes ---------------------------------------

    @Test
    fun `the duration is kept in seconds and derived into minutes`() {
        val movie = SubjectParser.parseDetails(fixture("subject_get_movie.json"))

        assertEquals(7200L, movie.durationSeconds!!)
        assertEquals(120, movie.durationMinutes!!)

        val series = SubjectParser.parseDetails(fixture("subject_get_series.json"))

        assertEquals(2700L, series.durationSeconds!!)
        assertEquals(45, series.durationMinutes!!)
    }

    @Test
    fun `a missing duration leaves both duration fields null`() {
        val details = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1" }"""))

        assertNull(details.durationSeconds)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `a zero duration is a duration, not a missing one`() {
        val numeric = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": 0 }"""))
        val string = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": "0" }"""))

        // A duration is a MEASUREMENT: zero seconds is a value, and the
        // minutes are derived from the accepted seconds.
        assertEquals(0L, numeric.durationSeconds!!)
        assertEquals(0, numeric.durationMinutes!!)
        assertEquals(0L, string.durationSeconds!!)
        assertEquals(0, string.durationMinutes!!)
    }

    @Test
    fun `an explicitly null duration stays null`() {
        val details = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": null }"""))

        assertNull(details.durationSeconds)
        assertNull(details.durationMinutes)
    }

    @Test
    fun `an invalid duration stays null`() {
        val text = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": "not a number" }"""))
        val fractional = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": 12.5 }"""))
        val container = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1", "duration": { "seconds": 12 } }"""))

        assertNull(text.durationSeconds)
        assertNull(text.durationMinutes)
        // A fractional duration is rejected, not truncated to 12.
        assertNull(fractional.durationSeconds)
        assertNull(fractional.durationMinutes)
        assertNull(container.durationSeconds)
        assertNull(container.durationMinutes)
    }

    // ---- 17 — genres as a list -------------------------------------------------

    @Test
    fun `the genres are read from a list`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_movie.json"))

        assertEquals(listOf("Drama", "Thriller"), details.genres)
    }

    // ---- 18 — genres as a scalar -------------------------------------------------

    @Test
    fun `a scalar genre becomes a single entry list`() {
        val details = SubjectParser.parseDetails(fixture("subject_get_series.json"))

        assertEquals(listOf("Drama"), details.genres)
    }

    @Test
    fun `a subject without a usable genre has an empty genre list`() {
        val details = SubjectParser.parseDetails(JSONObject("""{ "subjectId": "s-1" }"""))

        assertTrue(details.genres.isEmpty())
    }

    @Test
    fun `an empty genre list falls through to genres`() {
        val subject = JSONObject(
            """{ "subjectId": "s-1", "genre": [], "genres": ["Action"] }"""
        )

        assertEquals(listOf("Action"), SubjectParser.parseDetails(subject).genres)
    }

    @Test
    fun `an object-valued genre does not shadow a valid genres array`() {
        val subject = JSONObject(
            """{ "subjectId": "s-1", "genre": { "name": "Drama" }, "genres": ["Action", "Comedy"] }"""
        )

        // An object is not a genre collection, so the chain continues to
        // `genres` instead of stopping on the unsupported value.
        assertEquals(listOf("Action", "Comedy"), SubjectParser.parseDetails(subject).genres)
    }

    @Test
    fun `an object-valued genre with no fallback yields no genres`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "genre": { "name": "Drama" } }""")

        assertTrue(SubjectParser.parseDetails(subject).genres.isEmpty())
    }

    @Test
    fun `malformed entries inside a genre array are skipped`() {
        val subject = JSONObject(
            """{ "subjectId": "s-1", "genre": [ { "name": "Drama" }, ["nested"], "Action", 5 ] }"""
        )

        // A nested object or array is not a genre name and is dropped
        // rather than stringified into a JSON blob.
        assertEquals(listOf("Action", "5"), SubjectParser.parseDetails(subject).genres)
    }

    @Test
    fun `an array of only malformed entries yields no genres`() {
        val subject = JSONObject("""{ "subjectId": "s-1", "genre": [ { "name": "Drama" } ] }""")

        assertTrue(SubjectParser.parseDetails(subject).genres.isEmpty())
    }

    // ---- 19 — missing and malformed collections -----------------------------------

    @Test
    fun `an envelope with neither collection yields an empty list`() {
        val subjects = SubjectParser.parseSearchResults(fixture("search_missing_results.json"))

        assertTrue(subjects.isEmpty())
    }

    @Test
    fun `malformed search collections yield an empty list instead of throwing`() {
        val bodies = listOf(
            JSONObject("""{}"""),
            JSONObject("""{ "results": "not an array" }"""),
            JSONObject("""{ "results": [ "not an object" ] }"""),
            JSONObject("""{ "results": [ { "subjects": "not an array" } ] }"""),
            JSONObject("""{ "list": { "not": "an array" } }""")
        )

        bodies.forEach { body ->
            assertTrue("the body $body must yield an empty list", SubjectParser.parseSearchResults(body).isEmpty())
        }
    }

    @Test
    fun `a non-object entry inside a usable collection is skipped`() {
        val body = JSONObject(
            """
            {
              "list": [ "not an object", { "subjectId": "syn-list-1" } ]
            }
            """.trimIndent()
        )

        val subjects = SubjectParser.parseSearchResults(body)

        assertEquals(1, subjects.size)
        assertEquals("syn-list-1", subjects.single().subjectId)
    }

    // ---- 20 — no network access ----------------------------------------------------

    @Test
    fun `the parser holds no client, repository or network dependency`() {
        // The parser is a pure function over a parsed body: it must not
        // reach for a transport, a repository or a socket.
        val forbidden = listOf(
            "com.tribalflix.app.api.MovieBoxClient",
            "com.tribalflix.app.repository.MovieBoxRepository",
            "okhttp3.OkHttpClient"
        )

        val held = SubjectParser::class.java.declaredFields.map { it.type.name }

        forbidden.forEach { name ->
            assertTrue("the parser must not hold a $name", held.none { it == name })
        }
    }
}

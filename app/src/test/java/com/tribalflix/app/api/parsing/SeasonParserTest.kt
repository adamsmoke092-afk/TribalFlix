package com.tribalflix.app.api.parsing

import com.tribalflix.app.api.model.EpisodeNumbersField
import com.tribalflix.app.api.model.TargetValidation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The season structure and the target validation (§5.2, §8.4.1, §8.4.2).
 *
 * **Stage 3.** Every case is built by **parsing JSON text**, so the
 * `JSONObject.NULL` sentinel, the empty array and the wrong types are the
 * real parsed values.
 */
class SeasonParserTest {

    private fun season(json: String): JSONObject = JSONObject(json)

    private fun structure(seasonsJson: String): JSONObject =
        JSONObject("""{"seasons":$seasonsJson}""")

    // ---- the structure ----------------------------------------------------

    @Test
    fun `a seasons array is parsed`() {
        val seasons = parseSeasons(
            structure("""[{"se":1,"maxEp":10,"episodeNumbers":[1,2,3]}]""")
        )
        assertEquals(1, seasons.size)
        assertEquals(1, seasons[0].season)
        assertEquals(10, seasons[0].maxEpisode)
        assertEquals(listOf(1, 2, 3), seasons[0].episodeList)
    }

    @Test
    fun `a seasons object wrapping an array is parsed`() {
        val seasons = parseSeasons(
            JSONObject("""{"seasons":{"seasons":[{"se":2,"maxEp":4}]}}""")
        )
        assertEquals(1, seasons.size)
        assertEquals(2, seasons[0].season)
    }

    @Test
    fun `an empty or missing seasons list yields no seasons`() {
        assertEquals(0, parseSeasons(structure("""[]""")).size)
        assertEquals(0, parseSeasons(JSONObject("""{}""")).size)
        assertEquals(0, parseSeasons(JSONObject("""{"seasons":null}""")).size)
    }

    @Test
    fun `a season without a number is skipped`() {
        val seasons = parseSeasons(structure("""[{"maxEp":4},{"se":3,"maxEp":2}]"""))
        assertEquals(1, seasons.size)
        assertEquals(3, seasons[0].season)
    }

    // ---- the episodeNumbers presence contract (§8.4.1) --------------------

    @Test
    fun `an absent episodeNumbers field is Absent`() {
        val seasons = parseSeasons(structure("""[{"se":1,"maxEp":5}]"""))
        assertTrue(seasons[0].episodeNumbers is EpisodeNumbersField.Absent)
    }

    @Test
    fun `an explicit JSON null episodeNumbers is Null and not Absent`() {
        val seasons = parseSeasons(structure("""[{"se":1,"maxEp":5,"episodeNumbers":null}]"""))
        assertTrue(seasons[0].episodeNumbers is EpisodeNumbersField.Null)
    }

    @Test
    fun `a wrong-typed episodeNumbers is Invalid`() {
        val seasons = parseSeasons(structure("""[{"se":1,"episodeNumbers":10}]"""))
        assertTrue(seasons[0].episodeNumbers is EpisodeNumbersField.Invalid)
        val strings = parseSeasons(structure("""[{"se":1,"episodeNumbers":"1,2"}]"""))
        assertTrue(strings[0].episodeNumbers is EpisodeNumbersField.Invalid)
        val obj = parseSeasons(structure("""[{"se":1,"episodeNumbers":{"1":true}}]"""))
        assertTrue(obj[0].episodeNumbers is EpisodeNumbersField.Invalid)
    }

    @Test
    fun `an empty episodeNumbers array is Listed and empty — never Absent`() {
        val seasons = parseSeasons(structure("""[{"se":1,"maxEp":10,"episodeNumbers":[]}]"""))
        val field = seasons[0].episodeNumbers
        assertTrue(field is EpisodeNumbersField.Listed)
        assertEquals(emptyList<Int>(), seasons[0].episodeList)
    }

    @Test
    fun `a populated episodeNumbers array is Listed`() {
        val seasons = parseSeasons(structure("""[{"se":1,"episodeNumbers":[1,2,3]}]"""))
        val field = seasons[0].episodeNumbers
        assertTrue(field is EpisodeNumbersField.Listed)
        assertEquals(listOf(1, 2, 3), seasons[0].episodeList)
    }

    // ---- maxEp ------------------------------------------------------------

    @Test
    fun `maxEp is a positive integer or null`() {
        assertEquals(10, parseSeasons(structure("""[{"se":1,"maxEp":10}]"""))[0].maxEpisode)
        assertEquals(null, parseSeasons(structure("""[{"se":1}]"""))[0].maxEpisode)
        assertEquals(null, parseSeasons(structure("""[{"se":1,"maxEp":null}]"""))[0].maxEpisode)
        assertEquals(null, parseSeasons(structure("""[{"se":1,"maxEp":0}]"""))[0].maxEpisode)
        assertEquals(null, parseSeasons(structure("""[{"se":1,"maxEp":-3}]"""))[0].maxEpisode)
        assertEquals(null, parseSeasons(structure("""[{"se":1,"maxEp":"10"}]"""))[0].maxEpisode)
    }

    // ---- the resolutions ladder -------------------------------------------

    @Test
    fun `the resolutions ladder keeps the wire value and derives the label`() {
        val seasons = parseSeasons(
            structure("""[{"se":1,"resolutions":[{"resolution":1080},{"resolution":"1080p"}]}]""")
        )
        assertEquals(2, seasons[0].resolutions.size)
        assertEquals("1080p", seasons[0].resolutions[0].label)
        assertEquals(1080, seasons[0].resolutions[0].resolution)
        assertEquals("1080p", seasons[0].resolutions[1].label)
        assertEquals(null, seasons[0].resolutions[1].resolution)
        assertEquals(listOf(1080), seasons[0].queryableResolutions)
    }

    // ---- target validation (§8.4.2) ---------------------------------------

    private fun seasonsOf(json: String) = parseSeasons(structure(json))

    @Test
    fun `a valid episode in the declared list is valid`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"episodeNumbers":[1,2,3]}]"""), 1, 2)
        assertEquals(TargetValidation.Valid(1, 2), result)
    }

    @Test
    fun `an episode outside the declared list is rejected`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"episodeNumbers":[1,2,3]}]"""), 1, 5)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("not in season 1"))
    }

    @Test
    fun `an unknown season is rejected`() {
        val result = validateTarget(seasonsOf("""[{"se":1},{"se":3}]"""), 2, 1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("does not exist"))
    }

    @Test
    fun `an episode beyond the declared maxEp is rejected`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"maxEp":5}]"""), 1, 6)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("exceeds"))
    }

    @Test
    fun `an empty episode list rejects every episode`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"maxEp":10,"episodeNumbers":[]}]"""), 1, 1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("empty episodeNumbers"))
    }

    @Test
    fun `an explicit null episode list rejects every episode`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"maxEp":10,"episodeNumbers":null}]"""), 1, 1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("null"))
    }

    @Test
    fun `a wrong-typed episode list rejects every episode`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"episodeNumbers":10}]"""), 1, 1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("non-array"))
    }

    @Test
    fun `an absent episode list with no usable maxEp rejects every episode`() {
        val result = validateTarget(seasonsOf("""[{"se":1}]"""), 1, 1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("neither episodeNumbers"))
    }

    @Test
    fun `an absent episode list falls back to the declared range`() {
        val ok = validateTarget(seasonsOf("""[{"se":1,"maxEp":5}]"""), 1, 4)
        assertEquals(TargetValidation.Valid(1, 4), ok)
        val tooBig = validateTarget(seasonsOf("""[{"se":1,"maxEp":5}]"""), 1, 6)
        assertTrue(tooBig is TargetValidation.Rejected)
    }

    @Test
    fun `a non-positive episode is rejected`() {
        val result = validateTarget(seasonsOf("""[{"se":1,"episodeNumbers":[1,2,3]}]"""), 1, -1)
        assertTrue(result is TargetValidation.Rejected)
        assertTrue((result as TargetValidation.Rejected).reason.contains("positive"))
    }

    @Test
    fun `episode zero selects the default from the metadata`() {
        // The first entry of the declared list.
        assertEquals(
            TargetValidation.Valid(1, 2),
            validateTarget(seasonsOf("""[{"se":1,"episodeNumbers":[2,3]}]"""), 1, 0)
        )
        // The first episode of the declared range.
        assertEquals(
            TargetValidation.Valid(1, 1),
            validateTarget(seasonsOf("""[{"se":1,"maxEp":5}]"""), 1, 0)
        )
    }

    @Test
    fun `a default is never chosen when the metadata is incomplete`() {
        val result = validateTarget(seasonsOf("""[{"se":1}]"""), 1, 0)
        assertTrue(result is TargetValidation.Rejected)
    }

    @Test
    fun `an empty structure rejects the target`() {
        val result = validateTarget(emptyList(), 1, 1)
        assertTrue(result is TargetValidation.Rejected)
    }
}

package com.tribalflix.app

import org.json.JSONObject

/**
 * Loads a JSON fixture from the test classpath.
 *
 * **Stage 1.** Android's `org.json` is a platform stub that throws
 * "not mocked" in a JVM unit test, so the test classpath carries a real
 * implementation (`org.json:json`, test-only — the app's runtime `org.json`
 * is unchanged). Every fixture is therefore parsed by the same code the app
 * would use, and the fixture files are plain JSON on disk.
 *
 * Fixtures live in `app/src/test/resources/fixtures/`. They are synthetic
 * and sanitised: no signed URL, no cookie, no token, no temporary playable
 * URL.
 */
object JsonFixture {

    /** Loads a fixture by its path under `fixtures/`, e.g. "resource_general.json". */
    fun load(name: String): String {
        val path = if (name.startsWith("/")) name else "/fixtures/$name"
        val stream = JsonFixture::class.java.getResourceAsStream(path)
            ?: throw IllegalArgumentException("fixture not found on the classpath: $path")
        return stream.bufferedReader().use { it.readText() }
    }

    /** Loads a fixture and parses it as a JSON object. */
    fun obj(name: String): JSONObject = JSONObject(load(name))
}

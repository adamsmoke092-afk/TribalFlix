package com.tribalflix.app.api.model

/**
 * The six failure classes of one resolution, plus the log of what was not
 * completed.
 *
 * **Stage 3.** The model only. The two functions that turn a Throwable
 * into a displayable string — `safeErrorMessage` and `safeDisplayMessage`
 * — arrive with **Stage 8**, which is where the diagnostic line that
 * renders them is wired (§14, Stage 8 step 5).
 */
data class ResolutionErrors(
    val seasons: String? = null,                 // the season-info fetch (§4.2) — SIXTH class
    val playInfo: String? = null,
    val resourcesGeneral: String? = null,
    val resourcesByResolution: String? = null,
    val resourceRecovery: String? = null,
    val captions: String? = null,
    /**
     * An ordered log of every request that was **not completed** —
     * refused by a request limit, rejected by the override contract, or
     * attempted and failed (§7.5.1's exception boundaries).
     *
     * The six stage fields above carry the FIRST failure of their class —
     * the one that explains the gap. This list carries every event, so
     * "two of the four resolution queries failed" is visible rather than
     * lost.
     */
    val events: List<String> = emptyList(),
    /** Resource entries dropped because their season/episode did not match the target (§7.5.2 step 1). */
    val resourcesNotMatching: Int? = null
) {
    val isEmpty: Boolean
        get() = seasons == null && playInfo == null && resourcesGeneral == null &&
            resourcesByResolution == null && resourceRecovery == null && captions == null &&
            events.isEmpty() && resourcesNotMatching == null
}

package com.battlesbudz.jarvis.v2.actions

/** Agent-owned visual fallback. This type is intentionally outside recipe step dispatch. */
enum class RecoveryRoute { ACCESSIBILITY_TREE, IDENTITY_OR_FAB, APP_FUNCTION, INTENT }

data class RouteAttempt(val route: RecoveryRoute, val failed: Boolean)

data class ExhaustedRoutes(val attempts: List<RouteAttempt>) {
    fun isComplete(): Boolean = RecoveryRoute.entries.all { route ->
        attempts.count { it.route == route && it.failed } == 1
    } && attempts.size == RecoveryRoute.entries.size
}

enum class VisualRisk { LOW, RISKY, UNKNOWN }
data class VisualPoint(val x: Int, val y: Int)
data class VisualObservation(val opaqueFrameId: String)
data class VisualTapRequest(
    val observation: VisualObservation,
    val targetSummary: String,
    val risk: VisualRisk,
    val explicitAgentApproval: Boolean = false,
)

data class VisualTapReport(
    /** False only when this build has no visual chooser wired. */
    val available: Boolean,
    val tapped: Boolean,
    val verified: Boolean?,
    val learnedIdentity: String?,
    val message: String,
    val evidence: List<String>,
)

fun interface VisualCoordinateChooser {
    /** Chooses a point from this current frame; it must not return a stored recipe coordinate. */
    suspend fun choose(observation: VisualObservation, targetSummary: String): VisualPoint?
}

interface VisualTapActuator {
    suspend fun tap(point: VisualPoint): Boolean
    suspend fun verifyAfterTap(before: VisualObservation, expectedMarker: String?): Boolean
    /** Return a non-sensitive identity summary for a node at the point, when available. */
    suspend fun learnIdentityAt(point: VisualPoint): String?
}

interface VisualLastResortTap {
    suspend fun tap(
        request: VisualTapRequest,
        routes: ExhaustedRoutes,
        expectedMarker: String? = null,
    ): VisualTapReport
}

/** Guarded implementation supplied to the agent layer only. */
class GuardedVisualLastResortTap(
    private val chooser: VisualCoordinateChooser,
    private val actuator: VisualTapActuator,
    private val evidenceSink: (String) -> Unit = {},
) : VisualLastResortTap {
    override suspend fun tap(
        request: VisualTapRequest,
        routes: ExhaustedRoutes,
        expectedMarker: String?,
    ): VisualTapReport {
        val routeEvidence = RecoveryRoute.entries.joinToString(",") { route ->
            val attempt = routes.attempts.singleOrNull { it.route == route }
            "${route.name.lowercase()}=${if (attempt?.failed == true) "failed" else "missing_or_not_failed"}"
        }
        if (!routes.isComplete()) return report(true, false, null, null,
            "Visual tap refused because required recovery routes are not recorded as failed.", listOf("routes=$routeEvidence"))
        if (request.risk != VisualRisk.LOW && !request.explicitAgentApproval)
            return report(true, false, null, null,
                "Visual tap refused; risky or unknown targets require explicit agent approval.", listOf("routes=$routeEvidence", "risk=${request.risk.name.lowercase()} approval=missing"))
        val point = chooser.choose(request.observation, request.targetSummary)
            ?: return report(true, false, null, null, "Visual coordinate chooser did not select a point.", listOf("routes=$routeEvidence", "chooser=no_point"))
        val tapped = actuator.tap(point)
        if (!tapped) return report(true, false, false, null, "Visual tap was not accepted.",
            listOf("routes=$routeEvidence", "coordinate=${point.x},${point.y}", "verification=not_run"))
        val verified = actuator.verifyAfterTap(request.observation, expectedMarker)
        val learned = actuator.learnIdentityAt(point)
        val learnedSummary = learned?.take(120) ?: "unavailable"
        return report(true, true, verified, learned,
            if (verified) "Visual tap completed and its result was verified." else "Visual tap completed, but result verification failed.",
            listOf("routes=$routeEvidence", "coordinate=${point.x},${point.y}",
                "verification=${if (verified) "verified" else "failed"}", "learned_identity=$learnedSummary"))
    }

    private fun report(available: Boolean, tapped: Boolean, verified: Boolean?, learned: String?, message: String,
                       evidence: List<String>): VisualTapReport {
        evidence.forEach(evidenceSink)
        return VisualTapReport(available, tapped, verified, learned, message, evidence)
    }
}

/** This build has no vision chooser wired; fail honestly without attempting a tap. */
object UnavailableVisualLastResortTap : VisualLastResortTap {
    override suspend fun tap(request: VisualTapRequest, routes: ExhaustedRoutes, expectedMarker: String?) =
        VisualTapReport(false, false, null, null,
            "Agent visual coordinate chooser is unavailable in this build; no tap was attempted.",
            listOf("visual_last_resort=unavailable", "tap=not_attempted"))
}

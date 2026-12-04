package dev.mate.trust

import dev.mate.tools.RiskTier
import java.util.Locale

enum class PolicyDecision {
    AUTO_ALLOW,
    AUTO_ALLOW_TRUSTED,
    REQUIRE_APPROVAL,
    REQUIRE_EXPLICIT_T3
}

data class TrustRule(
    val id: Long = 0L,
    val uuid: String = "",
    val toolId: String,
    val scopePattern: String = "*",
    val maxRiskTier: RiskTier = RiskTier.T2,
    val enabled: Boolean = true,
    val expiresAtMs: Long = 0L,
    val updatedAt: Long = 0L,
    val originDeviceId: String = ""
)

data class PolicyEvaluation(
    val decision: PolicyDecision,
    val effectiveTier: RiskTier,
    val matchedRule: TrustRule? = null,
    val reason: String
) {
    val canAutoExecute: Boolean
        get() = decision == PolicyDecision.AUTO_ALLOW || decision == PolicyDecision.AUTO_ALLOW_TRUSTED
}

/**
 * 4-Tier Risk & Autonomy Policy Engine:
 * - T0 (Passive / Read-Only): Always auto-run.
 * - T1 (Reversible Local State): Auto-run with silent audit log.
 * - T2 (External Communication & State Mutation): Requires approval unless covered by an explicit
 *       user-granted scoped TrustRule.
 * - T3 (High-Risk / Irreversible / Security-Sensitive): Always requires explicit interactive
 *       confirmation — never auto-approved.
 */
object AutonomyPolicyEngine {

    fun evaluate(
        toolId: String,
        riskTier: RiskTier,
        targetScope: String = "*",
        trustRules: List<TrustRule> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): PolicyEvaluation {
        return when (riskTier) {
            RiskTier.T0 -> PolicyEvaluation(
                decision = PolicyDecision.AUTO_ALLOW,
                effectiveTier = RiskTier.T0,
                reason = "T0 read-only tool auto-approved."
            )
            RiskTier.T1 -> PolicyEvaluation(
                decision = PolicyDecision.AUTO_ALLOW,
                effectiveTier = RiskTier.T1,
                reason = "T1 reversible local action auto-approved with audit trail."
            )
            RiskTier.T2 -> {
                val matched = trustRules.firstOrNull { rule ->
                    rule.enabled &&
                        (rule.expiresAtMs <= 0L || rule.expiresAtMs > nowMs) &&
                        rule.maxRiskTier.ordinal >= RiskTier.T2.ordinal &&
                        rule.toolId.equals(toolId, ignoreCase = true) &&
                        matchesScope(rule.scopePattern, targetScope)
                }
                if (matched != null) {
                    PolicyEvaluation(
                        decision = PolicyDecision.AUTO_ALLOW_TRUSTED,
                        effectiveTier = RiskTier.T2,
                        matchedRule = matched,
                        reason = "T2 action permitted by scoped trust rule (${matched.scopePattern})."
                    )
                } else {
                    PolicyEvaluation(
                        decision = PolicyDecision.REQUIRE_APPROVAL,
                        effectiveTier = RiskTier.T2,
                        reason = "T2 action requires approval or a scoped trust rule."
                    )
                }
            }
            RiskTier.T3 -> PolicyEvaluation(
                decision = PolicyDecision.REQUIRE_EXPLICIT_T3,
                effectiveTier = RiskTier.T3,
                reason = "T3 high-risk action always requires explicit confirmation."
            )
        }
    }

    fun matchesScope(pattern: String, target: String): Boolean {
        val p = pattern.trim().lowercase(Locale.ROOT)
        val t = target.trim().lowercase(Locale.ROOT)
        if (p.isEmpty() || p == "*") return true
        if (t.isEmpty() || t == "*") return false
        if (p == t) return true
        if (p.endsWith("*")) {
            val prefix = p.dropLast(1)
            return t.startsWith(prefix)
        }
        return t.contains(p)
    }
}

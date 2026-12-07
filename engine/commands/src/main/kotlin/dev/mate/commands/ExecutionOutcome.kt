package dev.mate.commands

/** Shared execution outcomes. Existing Room wire names are retained for compatibility. */
enum class ExecutionOutcome(val label: String) {
    PENDING("Pending"),
    SCHEDULED("Scheduled"),
    RUNNING("Running"),
    AWAITING_APPROVAL("Awaiting approval"),
    NEEDS_CLARIFICATION("Needs clarification"),
    NEEDS_INPUT("Awaiting input"),
    PAUSED_UNLOCK("Pending unlock"),
    WAITING_PERMISSIONS("Pending controls"),
    WAITING_FOREGROUND("Waiting for foreground access"),
    WAITING_NETWORK("Waiting for network"),
    DISPATCH_REQUESTED("Dispatch requested"),
    DISPATCH_UNVERIFIED("Dispatch unverified"),
    OUTCOME_UNKNOWN("Outcome unknown"),
    SUCCEEDED("Verified complete"),
    PARTIALLY_COMPLETED("Partially completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    EXPIRED("Expired"),
    UNSUPPORTED("Unsupported"),
    SKIPPED("Skipped");

    val verified get() = this == SUCCEEDED
    val awaitingInput get() = this == NEEDS_INPUT || this == NEEDS_CLARIFICATION
    val dispatched get() = this in setOf(DISPATCH_REQUESTED, DISPATCH_UNVERIFIED, OUTCOME_UNKNOWN)
    val waiting get() = awaitingInput || this in setOf(
        AWAITING_APPROVAL, PAUSED_UNLOCK, WAITING_PERMISSIONS, WAITING_FOREGROUND, WAITING_NETWORK
    )

    companion object {
        fun fromLegacy(
            success: Boolean,
            dispatched: Boolean = false,
            awaitingInput: Boolean = false,
            needsUnlock: Boolean = false
        ): ExecutionOutcome = when {
            dispatched -> DISPATCH_UNVERIFIED
            needsUnlock -> PAUSED_UNLOCK
            awaitingInput -> NEEDS_INPUT
            success -> SUCCEEDED
            else -> FAILED
        }
    }
}

/** The strongest evidence available from the message adapter, in order of observation. */
enum class MessageEvidence(val outcome: ExecutionOutcome) {
    PREPARED(ExecutionOutcome.PARTIALLY_COMPLETED),
    SEND_REQUESTED(ExecutionOutcome.DISPATCH_REQUESTED),
    OUTGOING_BUBBLE_OBSERVED(ExecutionOutcome.DISPATCH_UNVERIFIED),
    DELIVERY_VERIFIED(ExecutionOutcome.SUCCEEDED),
    READ_VERIFIED(ExecutionOutcome.SUCCEEDED)
}

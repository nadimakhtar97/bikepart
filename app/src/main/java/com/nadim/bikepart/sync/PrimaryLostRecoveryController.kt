package com.nadim.bikepart.sync

import kotlinx.coroutines.CancellationException

/** The server owns progress; this UI state holds only a bounded page and an
 * exact in-flight count submission. It is never copied into another account. */
internal data class PrimaryLostRecoveryUiState(
    val scope: PrimaryCheckoutScope,
    val actorUid: String,
    val recovery: PrimaryLostRecoveryStatus,
    val page: PrimaryLostCountPage? = null,
    val afterProductId: String? = null,
    val previousPages: List<String?> = emptyList(),
    val uncertainCounts: List<PrimaryLostCountInput> = emptyList(),
    val resolutionDone: Boolean = false,
)

internal sealed interface PrimaryLostRecoveryAction {
    data class Declare(val expected: PrimaryAuthorityStatus, val retiredConfirmed: Boolean, val unsyncedConfirmed: Boolean) : PrimaryLostRecoveryAction
    data class Discover(val expected: PrimaryAuthorityStatus) : PrimaryLostRecoveryAction
    data object Refresh : PrimaryLostRecoveryAction
    data object NextPage : PrimaryLostRecoveryAction
    data object PreviousPage : PrimaryLostRecoveryAction
    data class Record(val counts: List<PrimaryLostCountInput>) : PrimaryLostRecoveryAction
    data object RetryCounts : PrimaryLostRecoveryAction
    data object ResolveRequests : PrimaryLostRecoveryAction
    data object BeginVerification : PrimaryLostRecoveryAction
    data object ContinueVerification : PrimaryLostRecoveryAction
}

/** Caller supplies a current verified Admin connection and session-generation
 * fence. Every mutating action stays bound to the server's exact lost epoch. */
internal class PrimaryLostRecoveryController(private val client: PrimaryCheckoutClient, private val actor: ShopMembership) {
    private val wire = client.lostRecovery()
    init { require(actor.role == ShopRole.Admin && actor.uid == client.actorUid) }

    suspend fun execute(previous: PrimaryLostRecoveryUiState?, action: PrimaryLostRecoveryAction, current: () -> Boolean,
        publish: (PrimaryLostRecoveryUiState) -> Unit) {
        fun ensure() { if (!current()) throw CancellationException("Primary recovery session changed") }
        fun emit(state: PrimaryLostRecoveryUiState) {
            ensure()
            publish(state)
        }
        ensure()
        val authority = client.status()
        ensure()
        suspend fun page(state: PrimaryLostRecoveryUiState): PrimaryLostRecoveryUiState {
            ensure()
            if (state.recovery.state != "counting") return state.copy(page = null)
            val result = wire.countPage(state.recovery, state.afterProductId, 20)
            ensure()
            val confirmed = state.uncertainCounts.all { input ->
                result.products.any { it.productId == input.productId && it.countedQuantity == input.quantity &&
                    it.countVersion == (input.expectedCountVersion ?: 0) + 1 }
            }
            return state.copy(page = result, uncertainCounts = if (confirmed) emptyList() else state.uncertainCounts)
        }
        fun base(status: PrimaryLostRecoveryStatus) = PrimaryLostRecoveryUiState(client.scope, actor.uid, status)
        if (action is PrimaryLostRecoveryAction.Declare) {
            require(action.retiredConfirmed && action.unsyncedConfirmed)
            require(authority.primaryInstallationId == action.expected.primaryInstallationId && authority.authorityEpoch == action.expected.authorityEpoch &&
                authority.state in setOf("active", "draining", "recovery-required"))
            val status = wire.declareLost(authority, action.retiredConfirmed, action.unsyncedConfirmed)
            emit(page(base(status)))
            return
        }
        if (action is PrimaryLostRecoveryAction.Discover) {
            require(authority.primaryInstallationId == action.expected.primaryInstallationId && authority.authorityEpoch == action.expected.authorityEpoch &&
                authority.state == "recovery-required")
            val discovered = wire.discover(authority)
            val prior = previous?.takeIf { it.scope == client.scope && it.actorUid == actor.uid &&
                it.recovery.recoveryId == discovered.recoveryId }
            emit(page(prior?.copy(recovery = discovered) ?: base(discovered)))
            return
        }
        var state = requireNotNull(previous)
        require(state.scope == client.scope && state.actorUid == actor.uid && state.recovery.authorityEpoch == authority.authorityEpoch &&
            authority.state in setOf("recovery-required", "retired"))
        val latest = wire.status(state.recovery)
        state = state.copy(recovery = latest)
        ensure()
        suspend fun save(counts: List<PrimaryLostCountInput>) {
            require(state.recovery.state == "counting")
            emit(state.copy(uncertainCounts = counts))
            state = state.copy(uncertainCounts = counts)
            wire.recordCounts(state.recovery, counts)
            ensure()
            state = state.copy(recovery = wire.status(state.recovery), uncertainCounts = emptyList())
            emit(page(state))
        }
        suspend fun scanBatch() {
            repeat(10) {
                if (state.recovery.state != "verifying") return
                ensure()
                val next = wire.verifyPage(state.recovery)
                state = state.copy(recovery = next, page = null)
                emit(state)
            }
        }
        when (action) {
            PrimaryLostRecoveryAction.Refresh -> emit(page(state))
            PrimaryLostRecoveryAction.NextPage -> {
                val currentPage = requireNotNull(state.page)
                require(state.uncertainCounts.isEmpty() && !currentPage.done && currentPage.nextProductId != null)
                emit(page(state.copy(afterProductId = currentPage.nextProductId,
                    previousPages = state.previousPages + state.afterProductId)))
            }
            PrimaryLostRecoveryAction.PreviousPage -> {
                require(state.uncertainCounts.isEmpty() && state.previousPages.isNotEmpty())
                emit(page(state.copy(afterProductId = state.previousPages.last(), previousPages = state.previousPages.dropLast(1))))
            }
            is PrimaryLostRecoveryAction.Record -> {
                val products = requireNotNull(state.page).products.associateBy { it.productId }
                require(state.uncertainCounts.isEmpty() && action.counts.size in 1..20 &&
                    action.counts.map { it.productId }.distinct().size == action.counts.size)
                for (input in action.counts) {
                    val product = requireNotNull(products[input.productId])
                    require(input.expectedCountVersion == product.countVersion && input.quantity >= 0 &&
                        (!product.archived || input.quantity == 0L))
                }
                save(action.counts)
            }
            PrimaryLostRecoveryAction.RetryCounts -> {
                require(state.uncertainCounts.isNotEmpty())
                save(state.uncertainCounts)
            }
            PrimaryLostRecoveryAction.ResolveRequests -> {
                require(state.recovery.state == "counting" && state.uncertainCounts.isEmpty())
                var pages = 0
                do {
                    ensure()
                    val result = wire.resolveRequests(state.recovery)
                    require(result.done || result.resolved > 0)
                    state = state.copy(recovery = wire.status(state.recovery), resolutionDone = result.done)
                    emit(state)
                    pages++
                } while (!result.done && pages < 10)
            }
            PrimaryLostRecoveryAction.BeginVerification -> {
                require(state.uncertainCounts.isEmpty() && state.recovery.state == "counting")
                state = state.copy(recovery = wire.beginVerification(state.recovery), page = null)
                emit(state)
                scanBatch()
                if (state.recovery.state == "counting") emit(page(state.copy(afterProductId = null, previousPages = emptyList())))
            }
            PrimaryLostRecoveryAction.ContinueVerification -> {
                require(state.recovery.state == "verifying")
                scanBatch()
                if (state.recovery.state == "counting") emit(page(state.copy(afterProductId = null, previousPages = emptyList())))
            }
            is PrimaryLostRecoveryAction.Declare, is PrimaryLostRecoveryAction.Discover -> error("handled")
        }
    }
}

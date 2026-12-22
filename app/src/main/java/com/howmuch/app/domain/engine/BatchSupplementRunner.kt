package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.TimelineDao
import com.howmuch.app.data.local.collectSuspectCandidates
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.model.TransactionStatus
import kotlinx.coroutines.CancellationException

internal class BatchSupplementRunner(
    private val store: RoomAccountingStore,
    private val timeline: TimelineDao,
    private val fusionEngine: DeduplicationFusionEngine
) {
    /**
     * Pure suspend DB evaluation with NO thread switch so it can safely be called
     * both from an IO preview coroutine and directly inside [store.atomic].
     */
    suspend fun computeOptions(
        groups: List<DuplicateSuspectGroup>
    ): List<Pair<DuplicateSuspectGroup, BatchMatch>> {
        val accounts = store.getAccounts().associateBy { it.id }
        val logs = store.getCalibrationLogs()
        val eligible = groups.mapNotNull { group ->
            val tier = group.batchMatch(accounts[group.primary.accountId], logs) ?: return@mapNotNull null
            group to tier
        }
        val protected = eligible.flatMap { listOf(it.first.primary.id, it.first.duplicate.id) }
            .chunked(400)
            .flatMap { timeline.protectedIds(it) }
            .toSet()
        return eligible.filter { it.first.primary.id !in protected && it.first.duplicate.id !in protected }
    }

    suspend fun supplement(
        selected: List<Pair<DuplicateSuspectGroup, BatchMatch>>,
        dismissedPairs: Set<String>
    ): BatchMergeReport = try {
        store.atomic {
            val current = DuplicateDetector.detectSuspects(
                collectSuspectCandidates(timeline),
                dismissedPairs
            )
            val valid = computeOptions(current.filter { g -> selected.any { it.first.pairKey == g.pairKey } })
            check(selected.isNotEmpty() && valid.size == selected.size && valid.toSet() == selected.toSet())
            for ((g, _) in valid) {
                val a = if (g.primary.status == TransactionStatus.BOOKED) g.primary else g.duplicate
                val b = if (g.primary.id == a.id) g.duplicate else g.primary
                check(store.attachedPlan(a.id) == null && store.attachedPlan(b.id) == null)
                check(store.getRelatedTransactions(a.id).isEmpty() && store.getRelatedTransactions(b.id).isEmpty())
                val entries = store.entries(a.id)
                val account = requireNotNull(store.getAccountById(a.accountId))
                check(entries.size == 1 && store.entries(b.id).isEmpty())
                val merged = requireNotNull(fusionEngine.mergeTransactionsManually(a.id, b.id))
                check(
                    merged.id == a.id &&
                        merged.status == TransactionStatus.BOOKED &&
                        store.entries(a.id) == entries &&
                        store.entries(b.id).isEmpty() &&
                        account == store.getAccountById(a.accountId)
                )
            }
        }
        BatchMergeReport(selected.size, 0, 0, "已补充 ${selected.size} 组凭据，余额不变，可整批撤销")
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        BatchMergeReport(0, 0, selected.size, "记录已变化或不符合条件，整批未写入，请重新核对")
    }
}

package com.howmuch.app.ui

import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BatchMergeReport
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.MergeCaseKind
import com.howmuch.app.domain.engine.MergeExecutionResult
import com.howmuch.app.domain.engine.MergeImpactPreview
import com.howmuch.app.domain.engine.computeMergePreview
import com.howmuch.app.domain.model.TransactionStatus

internal object MainViewModelReconcileHelper {

    suspend fun mergeWithResult(
        store: RoomAccountingStore,
        fusionEngine: DeduplicationFusionEngine,
        primaryId: String,
        secondaryId: String,
        preview: MergeImpactPreview?
    ): MergeExecutionResult {
        val outcome = runCatching {
            val merged = fusionEngine.mergeTransactionsManually(primaryId, secondaryId)
            when (merged?.status) {
                TransactionStatus.BOOKED -> MergeExecutionResult(
                    succeeded = true,
                    merged = merged,
                    message = if (preview?.caseKind == MergeCaseKind.D_REVERSAL_DUPLICATE) {
                        "已合并并冲回 1 笔重复支出，两份凭据已保留"
                    } else if (preview?.caseKind == MergeCaseKind.C_SUPPLEMENT_ONLY) {
                        "已补充凭据，原有入账和余额不变"
                    } else {
                        "已合并为 1 笔入账，两份凭据已保留"
                    },
                    preview = preview
                )
                TransactionStatus.PENDING_REVIEW -> MergeExecutionResult(
                    succeeded = true,
                    merged = merged,
                    message = "凭据已合并，仍待确认实际账户与金额",
                    preview = preview
                )
                else -> MergeExecutionResult(
                    succeeded = false,
                    merged = null,
                    message = "未合并：请检查账户、订单号冲突、历史备注或关联退款",
                    preview = preview
                )
            }
        }
        return outcome.getOrElse {
            MergeExecutionResult(
                succeeded = false,
                merged = null,
                message = "合并失败，账本未写入，请刷新后重试",
                preview = preview
            )
        }
    }
    suspend fun previewForPair(
        store: RoomAccountingStore,
        primary: TransactionEntity,
        duplicate: TransactionEntity,
        chosen: Boolean,
        accounts: List<AccountEntity>,
        calibrationLogs: List<BalanceCalibrationLogEntity>
    ): MergeImpactPreview {
        val pRel = store.getRelatedTransactions(primary.id).isNotEmpty()
        val dRel = store.getRelatedTransactions(duplicate.id).isNotEmpty()
        return computeMergePreview(
            primary = primary,
            duplicate = duplicate,
            chosen = chosen,
            accounts = accounts,
            calibrationLogs = calibrationLogs,
            primaryHasRelated = pRel,
            duplicateHasRelated = dRel
        )
    }
}

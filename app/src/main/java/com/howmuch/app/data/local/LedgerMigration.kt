package com.howmuch.app.data.local

import androidx.room.migration.Migration
import com.howmuch.app.data.local.entity.LEGACY_TRANSFER_REVIEW
import androidx.sqlite.db.SupportSQLiteDatabase

val ledgerMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (name in listOf("channel", "reviewReason", "candidateId", "coverage")) {
            db.execSQL("ALTER TABLE transactions ADD COLUMN $name TEXT")
        }
        db.execSQL("""UPDATE transactions SET reviewReason = ?
            WHERE type='TRANSFER' AND status='BOOKED' AND targetAccountId IS NULL AND deletedAt IS NULL""",
            arrayOf(LEGACY_TRANSFER_REVIEW))
        db.execSQL("ALTER TABLE transactions ADD COLUMN dateOnly INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE transactions ADD COLUMN evidence TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("UPDATE transactions SET dateOnly=1 WHERE autoNote LIKE '%纯日期流水%'")
        db.execSQL("ALTER TABLE balance_calibration_logs ADD COLUMN unexplainedCents INTEGER")
        db.execSQL("""CREATE TABLE ledger_entries (
            transactionId TEXT NOT NULL, accountId TEXT NOT NULL, deltaCents INTEGER NOT NULL,
            occurredAt INTEGER NOT NULL, currency TEXT NOT NULL, PRIMARY KEY(transactionId,accountId))""")
        db.execSQL("CREATE INDEX index_ledger_entries_accountId_occurredAt ON ledger_entries(accountId,occurredAt)")
        // Index the legacy effects without reapplying them to the stored balance.
        db.execSQL("""INSERT INTO ledger_entries SELECT id,accountId,
            CASE WHEN type IN ('INCOME','REFUND') THEN baseAmountCents ELSE -baseAmountCents END,
            occurredAt,'CNY' FROM transactions WHERE status='BOOKED' AND deletedAt IS NULL""")
        db.execSQL("""INSERT INTO ledger_entries SELECT id,targetAccountId,baseAmountCents,occurredAt,'CNY'
            FROM transactions WHERE type='TRANSFER' AND status='BOOKED' AND deletedAt IS NULL
            AND targetAccountId IS NOT NULL AND targetAccountId <> accountId""")
    }
}

val historyMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE undo_parts (rowKey TEXT NOT NULL PRIMARY KEY, token TEXT NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE notification_queue (transactionId TEXT NOT NULL PRIMARY KEY, version INTEGER NOT NULL, fresh INTEGER NOT NULL)")
    }
}

val reviewMigration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN separateDecisions TEXT")
    }
}

val fundingMigration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN userConfirmed INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX index_transactions_externalOrderNo ON transactions(externalOrderNo)")
        db.execSQL("CREATE INDEX index_transactions_accountId_baseAmountCents_occurredAt ON transactions(accountId,baseAmountCents,occurredAt)")
        db.execSQL("CREATE TABLE repair_parts (rowKey TEXT NOT NULL PRIMARY KEY, token TEXT NOT NULL, payload TEXT NOT NULL, afterHash TEXT NOT NULL)")
    }
}

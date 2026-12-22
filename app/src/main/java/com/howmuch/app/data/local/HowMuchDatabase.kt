package com.howmuch.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.howmuch.app.data.local.dao.AccountDao
import com.howmuch.app.data.local.dao.BalanceCalibrationDao
import com.howmuch.app.data.local.dao.BudgetDao
import com.howmuch.app.data.local.dao.CategoryDao
import com.howmuch.app.data.local.dao.MerchantCategoryRuleDao
import com.howmuch.app.data.local.dao.ParseRuleDao
import com.howmuch.app.data.local.dao.RawEventDao
import com.howmuch.app.data.local.dao.TagDao
import com.howmuch.app.data.local.dao.TransactionDao
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.local.entity.TransactionTagCrossRef

@Database(
    entities = [
        ScheduleSeries::class, Schedule::class, TimeChange::class, ProofIndex::class, AccountEntity::class,
        com.howmuch.app.data.local.entity.RepairPart::class,
        com.howmuch.app.data.local.entity.UndoPart::class,
        com.howmuch.app.data.local.entity.QueuedNotice::class,
        com.howmuch.app.data.local.entity.LedgerEntry::class,
        CategoryEntity::class,
        TagEntity::class,
        TransactionTagCrossRef::class,
        TransactionEntity::class,
        RawEventEntity::class,
        BudgetEntity::class,
        ParseRuleEntity::class,
        MerchantCategoryRuleEntity::class,
        BalanceCalibrationLogEntity::class
    ],
    version = 7,
    exportSchema = true
)
@TypeConverters(RoomConverters::class)
abstract class HowMuchDatabase : RoomDatabase() {
    abstract fun timeline(): TimelineDao
    abstract fun historyDao(): com.howmuch.app.data.local.dao.HistoryDao
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun tagDao(): TagDao
    abstract fun transactionDao(): TransactionDao
    abstract fun rawEventDao(): RawEventDao
    abstract fun budgetDao(): BudgetDao
    abstract fun parseRuleDao(): ParseRuleDao
    abstract fun merchantCategoryRuleDao(): MerchantCategoryRuleDao
    abstract fun balanceCalibrationDao(): BalanceCalibrationDao
}

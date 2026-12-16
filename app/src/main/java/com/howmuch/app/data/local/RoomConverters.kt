package com.howmuch.app.data.local

import androidx.room.TypeConverter
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType

class RoomConverters {
    @TypeConverter
    fun fromTransactionType(v: TransactionType): String = v.name

    @TypeConverter
    fun toTransactionType(v: String): TransactionType = TransactionType.valueOf(v)

    @TypeConverter
    fun fromTransferSubType(v: TransferSubType?): String? = v?.name

    @TypeConverter
    fun toTransferSubType(v: String?): TransferSubType? = v?.let { TransferSubType.valueOf(it) }

    @TypeConverter
    fun fromAccountType(v: AccountType): String = v.name

    @TypeConverter
    fun toAccountType(v: String): AccountType = AccountType.valueOf(v)

    @TypeConverter
    fun fromDataSource(v: DataSource): String = v.name

    @TypeConverter
    fun toDataSource(v: String): DataSource = DataSource.valueOf(v)

    @TypeConverter
    fun fromTransactionStatus(v: TransactionStatus): String = v.name

    @TypeConverter
    fun toTransactionStatus(v: String): TransactionStatus = TransactionStatus.valueOf(v)
}

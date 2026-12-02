package com.findany.app.ui

import com.findany.app.R
import com.findany.app.data.shizuku.RelayQuotaException

internal fun RelayQuotaException.messageRes(): Int = when (limit) {
    RelayQuotaException.Limit.FileSize -> R.string.shizuku_relay_file_limit
    RelayQuotaException.Limit.BatchSize -> R.string.shizuku_relay_batch_limit
    RelayQuotaException.Limit.CacheSpace -> R.string.shizuku_relay_cache_full
}

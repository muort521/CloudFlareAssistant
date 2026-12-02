package com.muort.upworker.feature.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.muort.upworker.R
import com.muort.upworker.core.model.Account
import com.muort.upworker.core.model.AccountAnalyticsOverview
import com.muort.upworker.core.model.FreeTierUsageResult
import com.muort.upworker.core.model.Resource
import com.muort.upworker.core.model.TimeRange
import com.muort.upworker.core.model.UiMessage
import com.muort.upworker.core.repository.AnalyticsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class AccountAnalyticsViewModel @Inject constructor(
    private val analyticsRepository: AnalyticsRepository
) : ViewModel() {

    private val _state = MutableStateFlow<AccountAnalyticsState>(AccountAnalyticsState.Idle)
    val state: StateFlow<AccountAnalyticsState> = _state.asStateFlow()

    private val _overview = MutableStateFlow<AccountAnalyticsOverview?>(null)
    val overview: StateFlow<AccountAnalyticsOverview?> = _overview.asStateFlow()

    private val _currentTimeRange = MutableStateFlow(TimeRange.ONE_DAY)
    val currentTimeRange: StateFlow<TimeRange> = _currentTimeRange.asStateFlow()

    // 额度统计与所选时间范围无关，缓存后避免切换范围时重复请求
    private var freeQuotaAccountId: String? = null
    private var cachedFreeQuotaResult: FreeTierUsageResult? = null

    fun load(
        account: Account?,
        timeRange: TimeRange = TimeRange.ONE_DAY,
        refreshFreeQuota: Boolean = false
    ) {
        if (account == null) {
            _state.value = AccountAnalyticsState.Error(UiMessage.of(R.string.msg_please_select_account_first))
            return
        }

        _currentTimeRange.value = timeRange
        // 切换账号时先清空旧账号的额度缓存，避免请求失败时把旧账号数据展示到新账号
        if (freeQuotaAccountId != account.accountId) {
            freeQuotaAccountId = account.accountId
            cachedFreeQuotaResult = null
        }
        val shouldLoadFreeQuota = refreshFreeQuota || cachedFreeQuotaResult == null

        viewModelScope.launch {
            _state.value = AccountAnalyticsState.Loading

            val analyticsDeferred = async {
                analyticsRepository.getAccountAnalyticsOverview(account, timeRange)
            }
            val freeQuotaDeferred = async {
                if (shouldLoadFreeQuota) {
                    analyticsRepository.getFreeTierUsage(account)
                } else {
                    Resource.Success(cachedFreeQuotaResult ?: FreeTierUsageResult())
                }
            }

            val analyticsResult = analyticsDeferred.await()
            val freeQuotaResult = freeQuotaDeferred.await()

            if (freeQuotaResult is Resource.Success) {
                freeQuotaAccountId = account.accountId
                cachedFreeQuotaResult = freeQuotaResult.data
            }

            when (analyticsResult) {
                is Resource.Success -> {
                    val quotaResult = cachedFreeQuotaResult ?: FreeTierUsageResult()
                    val overview = analyticsResult.data.copy(
                        freeTierUsages = quotaResult.items,
                        quotaProfile = quotaResult.profile
                    )
                    _overview.value = overview
                    _state.value = AccountAnalyticsState.Success(overview)
                    @Suppress("DEPRECATION") // deprecated displayName is the static fallback intended for logs
                    Timber.d("Account analytics loaded for ${timeRange.displayName}: requests=${overview.requests}")
                }
                is Resource.Error -> {
                    _state.value = AccountAnalyticsState.Error(UiMessage.RawString(analyticsResult.message))
                    Timber.e("Failed to load account analytics: ${analyticsResult.message}")
                }
                is Resource.Loading -> {
                    // Already in loading state
                }
            }
        }
    }

    fun refresh(account: Account?) {
        load(account, _currentTimeRange.value, refreshFreeQuota = true)
    }

    fun changeTimeRange(account: Account?, timeRange: TimeRange) {
        load(account, timeRange)
    }
}

sealed class AccountAnalyticsState {
    object Idle : AccountAnalyticsState()
    object Loading : AccountAnalyticsState()
    data class Success(val overview: AccountAnalyticsOverview) : AccountAnalyticsState()
    data class Error(val message: UiMessage) : AccountAnalyticsState()
}

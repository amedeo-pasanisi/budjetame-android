package com.budjetame.android.data.dashboard

import com.budjetame.android.data.api.BudgetDto
import com.budjetame.android.data.api.DashboardApi
import com.budjetame.android.data.api.DashboardSummaryDto
import com.budjetame.android.data.api.TrendDto
import com.budjetame.android.data.api.TrendKind
import com.budjetame.android.data.api.toApiException
import retrofit2.HttpException

/** The dashboard operations the screen calls (UI-independent). */
interface DashboardGateway {
    /** The overview for one reference month ("YYYY-MM"). */
    suspend fun fetchSummary(month: String): DashboardSummaryDto

    /** One trend side over the inclusive month range ("YYYY-MM", from ≤ to). */
    suspend fun fetchTrend(kind: TrendKind, fromMonth: String, toMonth: String): TrendDto

    /** The Budget card's frame for the given Europe/Rome month ("YYYY-MM"),
     * or the current month when null. */
    suspend fun fetchBudget(month: String? = null): BudgetDto
}

/** The API-backed DashboardGateway (web issues #17, #65, #29). */
class ApiDashboardRepository(private val api: DashboardApi) : DashboardGateway {

    override suspend fun fetchSummary(month: String): DashboardSummaryDto = try {
        api.summary(month)
    } catch (error: HttpException) {
        throw error.toApiException()
    }

    override suspend fun fetchTrend(
        kind: TrendKind,
        fromMonth: String,
        toMonth: String,
    ): TrendDto = try {
        when (kind) {
            TrendKind.EXPENSE -> api.expenseTrend(fromMonth, toMonth)
            TrendKind.INCOME -> api.incomeTrend(fromMonth, toMonth)
            TrendKind.SAVINGS -> api.savingsTrend(fromMonth, toMonth)
        }
    } catch (error: HttpException) {
        throw error.toApiException()
    }

    override suspend fun fetchBudget(month: String?): BudgetDto = try {
        api.budget(month)
    } catch (error: HttpException) {
        throw error.toApiException()
    }
}

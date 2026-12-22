package com.onetapmanager.app.bridge

data class TodayItem(
    val id: String,
    val title: String,
    val detail: String,
    val module: String,
    val severity: String,
    val route: String,
    val value: Double?,
    val weight: Int
)

data class EmptyState(
    val title: String,
    val detail: String,
    val module: String,
    val cta: String
)

data class DataStatus(
    val salesReady: Boolean,
    val salesSource: String,
    val salesRows: Int,
    val reviewReady: Boolean
)

data class SalesResult(
    val kpis: KpiData,
    val monthly: List<MonthlyTrend>,
    val categories: List<CategoryBreakdown>
)

data class KpiData(
    val revenue: Double,
    val orders: Int,
    val customers: Int?,
    val avgOrderValue: Double?,
    val dateFrom: String,
    val dateTo: String
)

data class MonthlyTrend(
    val month: String,
    val revenue: Double
)

data class CategoryBreakdown(
    val name: String,
    val revenue: Double,
    val orders: Int,
    val percentage: Double
)

data class ImportResult(
    val success: Boolean,
    val rows: Int,
    val error: String?
)

data class InsightItem(
    val id: String,
    val title: String,
    val body: String,
    val module: String,
    val status: String,
    val severity: String
)

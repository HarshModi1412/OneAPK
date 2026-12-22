package com.onetapmanager.app.bridge

import com.chaquo.python.PyObject
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PythonBridge {

    private fun module(name: String): PyObject =
        Python.getInstance().getModule("backend.core.$name")

    // -- Auth (offline) --------------------------------------------------

    suspend fun localLogin(email: String, password: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val auth = module("auth")
                val result = auth.callAttr("verify_login", email, password)
                result.toJava(Boolean::class.java)
            } catch (_: Exception) {
                false
            }
        }

    suspend fun localRegister(email: String, password: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val auth = module("auth")
                val result = auth.callAttr("register_user", email, password)
                result.toJava(Boolean::class.java)
            } catch (_: Exception) {
                false
            }
        }

    suspend fun getUserPlan(email: String): String =
        withContext(Dispatchers.IO) {
            try {
                val auth = module("auth")
                val result = auth.callAttr("get_user_plan", email)
                result.toString()
            } catch (_: Exception) {
                "free"
            }
        }

    suspend fun configureSupabase(url: String, key: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val bootstrap = Python.getInstance().getModule("android_bootstrap")
                val result = bootstrap.callAttr("configure_supabase", url, key)
                result.toJava(Boolean::class.java)
            } catch (_: Exception) {
                false
            }
        }

    // -- Today -----------------------------------------------------------

    suspend fun todayBuild(email: String, limit: Int = 4): List<TodayItem> =
        withContext(Dispatchers.IO) {
            val result = module("today").callAttr("build", email, limit)
            result.asList().mapNotNull { parseTodayItem(it) }
        }

    suspend fun todayEmptyState(email: String): EmptyState =
        withContext(Dispatchers.IO) {
            val m = module("today").callAttr("empty_state", email)
                .toJava(Map::class.java) as Map<*, *>
            EmptyState(
                title = m["title"]?.toString() ?: "",
                detail = m["detail"]?.toString() ?: "",
                module = m["module"]?.toString() ?: "",
                cta = m["cta"]?.toString() ?: ""
            )
        }

    // -- Smart -----------------------------------------------------------

    suspend fun dataStatus(email: String): DataStatus =
        withContext(Dispatchers.IO) {
            val m = module("smart").callAttr("data_status", email)
                .toJava(Map::class.java) as Map<*, *>
            val sales = (m["sales"] as? Map<*, *>) ?: emptyMap<Any, Any>()
            DataStatus(
                salesReady = sales["ready"] == true,
                salesSource = sales["source"]?.toString() ?: "",
                salesRows = (sales["rows"] as? Number)?.toInt() ?: 0,
                reviewReady = ((m["review"] as? Map<*, *>)?.get("ready")) == true
            )
        }

    suspend fun buildInsights(email: String): List<InsightItem> =
        withContext(Dispatchers.IO) {
            val result = module("smart").callAttr("build_insights", email)
            result.asList().mapNotNull { parseInsight(it) }
        }

    // -- Analytics -------------------------------------------------------

    suspend fun salesAnalytics(email: String): SalesResult? =
        withContext(Dispatchers.IO) {
            val smart = module("smart")
            val txns = smart.callAttr("load_sales", email)
            if (txns == null || txns.toString() == "None") return@withContext null

            val analytics = module("analytics")
            val m = analytics.callAttr("sales_analytics", txns)
                .toJava(Map::class.java) as Map<*, *>

            val kpisMap = (m["kpis"] as? Map<*, *>) ?: return@withContext null
            val kpis = KpiData(
                revenue = (kpisMap["revenue"] as? Number)?.toDouble() ?: 0.0,
                orders = (kpisMap["orders"] as? Number)?.toInt() ?: 0,
                customers = (kpisMap["customers"] as? Number)?.toInt(),
                avgOrderValue = (kpisMap["avg_order_value"] as? Number)?.toDouble(),
                dateFrom = kpisMap["date_from"]?.toString() ?: "",
                dateTo = kpisMap["date_to"]?.toString() ?: ""
            )

            val monthly = (m["monthly"] as? List<*>)?.mapNotNull { row ->
                val r = (row as? Map<*, *>) ?: return@mapNotNull null
                MonthlyTrend(
                    month = r["month"]?.toString() ?: "",
                    revenue = (r["amount"] as? Number)?.toDouble() ?: 0.0
                )
            } ?: emptyList()

            val categories = (m["categories"] as? List<*>)?.mapNotNull { row ->
                val r = (row as? Map<*, *>) ?: return@mapNotNull null
                CategoryBreakdown(
                    name = r["category"]?.toString() ?: r["name"]?.toString() ?: "",
                    revenue = (r["revenue"] as? Number)?.toDouble() ?: 0.0,
                    orders = (r["orders"] as? Number)?.toInt() ?: 0,
                    percentage = (r["pct"] as? Number)?.toDouble() ?: 0.0
                )
            } ?: emptyList()

            SalesResult(kpis = kpis, monthly = monthly, categories = categories)
        }

    // -- Import ----------------------------------------------------------

    suspend fun importCsv(email: String, csvPath: String): ImportResult =
        withContext(Dispatchers.IO) {
            try {
                val smart = module("smart")
                smart.callAttr("ingest_upload", email, csvPath)
                val status = dataStatus(email)
                ImportResult(success = true, rows = status.salesRows, error = null)
            } catch (e: Exception) {
                ImportResult(success = false, rows = 0, error = e.message)
            }
        }

    // -- Connectors (for WorkManager) ------------------------------------

    suspend fun syncConnectors(email: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val connectors = module("connectors")
                connectors.callAttr("sync_all", email)
                true
            } catch (_: Exception) {
                false
            }
        }

    // -- Parsers ---------------------------------------------------------

    private fun parseTodayItem(obj: PyObject): TodayItem? {
        val m = try {
            obj.toJava(Map::class.java) as Map<*, *>
        } catch (_: Exception) {
            return null
        }
        return TodayItem(
            id = m["id"]?.toString() ?: return null,
            title = m["title"]?.toString() ?: "",
            detail = m["detail"]?.toString() ?: "",
            module = m["module"]?.toString() ?: "",
            severity = m["severity"]?.toString() ?: "attention",
            route = m["route"]?.toString() ?: "",
            value = (m["value"] as? Number)?.toDouble(),
            weight = (m["weight"] as? Number)?.toInt() ?: 2
        )
    }

    private fun parseInsight(obj: PyObject): InsightItem? {
        val m = try {
            obj.toJava(Map::class.java) as Map<*, *>
        } catch (_: Exception) {
            return null
        }
        return InsightItem(
            id = m["id"]?.toString() ?: return null,
            title = m["title"]?.toString() ?: "",
            body = m["body"]?.toString() ?: m["detail"]?.toString() ?: "",
            module = m["module"]?.toString() ?: "",
            status = m["status"]?.toString() ?: "pending",
            severity = m["severity"]?.toString() ?: "info"
        )
    }
}

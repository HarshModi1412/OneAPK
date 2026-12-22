package com.onetapmanager.app.ui.sales

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.onetapmanager.app.bridge.MonthlyTrend
import com.patrykandpatrick.vico.compose.axis.horizontal.rememberBottomAxis
import com.patrykandpatrick.vico.compose.axis.vertical.rememberStartAxis
import com.patrykandpatrick.vico.compose.chart.Chart
import com.patrykandpatrick.vico.compose.chart.column.columnChart
import com.patrykandpatrick.vico.compose.component.lineComponent
import com.patrykandpatrick.vico.core.axis.AxisPosition
import com.patrykandpatrick.vico.core.axis.formatter.AxisValueFormatter
import com.patrykandpatrick.vico.core.entry.ChartEntryModelProducer
import com.patrykandpatrick.vico.core.entry.FloatEntry

@Composable
fun RevenueChart(
    monthly: List<MonthlyTrend>,
    modifier: Modifier = Modifier
) {
    if (monthly.isEmpty()) return

    val primaryColor = MaterialTheme.colorScheme.primary

    val entries = remember(monthly) {
        monthly.mapIndexed { index, trend ->
            FloatEntry(x = index.toFloat(), y = trend.revenue.toFloat())
        }
    }

    val modelProducer = remember(entries) {
        ChartEntryModelProducer(entries)
    }

    val labels = remember(monthly) {
        monthly.map { it.month.takeLast(7) }
    }

    val bottomAxisFormatter =
        AxisValueFormatter<AxisPosition.Horizontal.Bottom> { value, _ ->
            labels.getOrElse(value.toInt()) { "" }
        }

    Chart(
        chart = columnChart(
            columns = listOf(
                lineComponent(
                    color = primaryColor,
                    thickness = 16.dp
                )
            )
        ),
        chartModelProducer = modelProducer,
        startAxis = rememberStartAxis(),
        bottomAxis = rememberBottomAxis(valueFormatter = bottomAxisFormatter),
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .padding(horizontal = 16.dp)
    )
}

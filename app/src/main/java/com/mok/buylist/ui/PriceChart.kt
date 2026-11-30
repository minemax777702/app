package com.mok.buylist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.lentaCatalog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

@Composable
internal fun PriceChart(points: List<ExpensePurchase>, zone: ZoneId) {
    if (points.isEmpty()) return
    val p = LocalPalette.current
    val values = points.mapNotNull { it.unitPrice }
    val min = values.min()
    val max = values.max()
    val padding = ((max.toDouble() - min) * .12).coerceAtLeast(max.toDouble() * .025).coerceAtLeast(100.0)
    val lo = (min - padding).coerceAtLeast(0.0)
    val hi = max + padding
    val first = points.first().at
    val last = points.last().at
    var selected by remember(points) { mutableIntStateOf(points.lastIndex) }
    val current = points[selected]
    val date = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    val shortDate = DateTimeFormatter.ofPattern("dd.MM")
    val axis = listOf(hi, (hi+lo)/2, lo)
    val chartColor = p.text
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(formatUiMoney(current.unitPrice!!), color = p.text, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            Text(date.format(Instant.ofEpochMilli(current.at).atZone(zone)), color = p.textSecondary, fontSize = 12.sp)
        }
        if (points.size > 1) {
            IconButton(onClick = { selected-- }, enabled = selected > 0) { Text("‹", fontSize = 24.sp, color = p.text) }
            IconButton(onClick = { selected++ }, enabled = selected < points.lastIndex) { Text("›", fontSize = 24.sp, color = p.text) }
        }
    }
    Row(Modifier.fillMaxWidth().height(168.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            axis.forEach { Text(formatUiMoney(it.toLong()), color = p.textSecondary, fontSize = 10.sp) }
        }
        Canvas(Modifier.weight(1f).fillMaxHeight().pointerInput(points) {
            detectTapGestures { tap ->
                val span = (last - first).coerceAtLeast(1L).toDouble()
                selected = points.indices.minBy { index ->
                    val x = if (last == first) size.width / 2f else ((points[index].at-first)/span*size.width).toFloat()
                    kotlin.math.abs(tap.x - x)
                }
            }
        }.semantics { contentDescription = "График цен. ${points.size} покупок. От ${formatUiMoney(min)} до ${formatUiMoney(max)}" }) {
            val pad = 7.dp.toPx()
            val width = (size.width - pad*2).coerceAtLeast(1f)
            val height = (size.height - pad*2).coerceAtLeast(1f)
            val span = (last-first).coerceAtLeast(1L).toDouble()
            val coords = points.map { point ->
                val x = if (last == first) .5 else (point.at-first)/span
                Offset(pad + width*x.toFloat(), pad + height*(1f-((point.unitPrice!!.toDouble()-lo)/(hi-lo)).toFloat()))
            }
            repeat(3) { index ->
                val y = pad + height*index/2
                drawLine(p.line, Offset(0f,y), Offset(size.width,y), strokeWidth = 1.dp.toPx())
            }
            if (coords.size > 1) {
                val line = Path().apply { moveTo(coords.first().x, coords.first().y); coords.drop(1).forEach { lineTo(it.x,it.y) } }
                val area = Path().apply {
                    moveTo(coords.first().x, pad+height); coords.forEach { lineTo(it.x,it.y) }
                    lineTo(coords.last().x,pad+height); close()
                }
                drawPath(area, Brush.verticalGradient(listOf(chartColor.copy(alpha=.15f), chartColor.copy(alpha=0f))))
                drawPath(line, chartColor, style = Stroke(width=2.dp.toPx(), cap=StrokeCap.Round))
            }
            val chosen = coords[selected]
            drawLine(p.textSecondary.copy(alpha=.5f), Offset(chosen.x,pad), Offset(chosen.x,pad+height), strokeWidth=1.dp.toPx())
            coords.forEachIndexed { index, pt ->
                if (coords.size <= 24 || index == selected) drawCircle(chartColor, if (index==selected) 5.dp.toPx() else 2.5.dp.toPx(), pt)
            }
            drawCircle(p.card, 2.dp.toPx(), chosen)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(shortDate.format(Instant.ofEpochMilli(first).atZone(zone)), color = p.textSecondary, fontSize = 11.sp)
        if (first != last) Text(shortDate.format(Instant.ofEpochMilli(last).atZone(zone)), color = p.textSecondary, fontSize = 11.sp)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Минимум" to min, "Максимум" to max).forEach { (label, value) ->
            Column(Modifier.weight(1f).clip(RoundedCornerShape(UiMetrics.nestedRadius)).background(p.field).padding(10.dp)) {
                Text(label, color = p.textSecondary, fontSize = 11.sp)
                Text(formatUiMoney(value), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

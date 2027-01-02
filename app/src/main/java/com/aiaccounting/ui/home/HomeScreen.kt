package com.aiaccounting.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiaccounting.core.DateLabels
import com.aiaccounting.core.Money
import com.aiaccounting.domain.DaySection
import com.aiaccounting.domain.HomeSummary
import com.aiaccounting.domain.Tx
import com.aiaccounting.domain.TxSource
import com.aiaccounting.domain.TxType
import com.aiaccounting.ui.components.EmojiBadge
import com.aiaccounting.ui.components.EmptyBlock
import com.aiaccounting.ui.components.SoftCard
import com.aiaccounting.ui.components.SourceChip
import com.aiaccounting.ui.theme.AlertRed
import com.aiaccounting.ui.theme.BrandBlue
import com.aiaccounting.ui.theme.BrandBlueDeep
import com.aiaccounting.ui.theme.BrandBlueSofter
import com.aiaccounting.ui.theme.HairLine
import com.aiaccounting.ui.theme.IncomeGreen
import com.aiaccounting.ui.theme.TextFaint
import com.aiaccounting.ui.theme.TextMain
import com.aiaccounting.ui.theme.TextSub
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun HomeScreen(
    state: HomeUiState,
    modifier: Modifier = Modifier,
    onTxClick: (Tx) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onQueryChange: (String) -> Unit = {},
    pendingCount: Int = 0,
    onPendingClick: () -> Unit = {},
    /** 通知使用权被系统关掉时置 true：顶上挂一条红色提醒，避免「安静失效」。 */
    notificationPermissionMissing: Boolean = false,
    notificationDisconnected: Boolean = false,
    onOpenNotificationPermission: () -> Unit = {},
    /** 无障碍服务没开时置 true：读屏记账（微信/淘宝/京东等）是停摆的。 */
    accessibilityMissing: Boolean = false,
    accessibilityDisconnected: Boolean = false,
    onOpenAccessibility: () -> Unit = {},
) {
    var hideAmounts by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        // 顶栏固定在列表上方，滚动时始终可见
        HomeTopBar(
            month = state.summary.monthLabel,
            onSettingsClick = onSettingsClick,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 84.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                HomeHeader(
                    summary = state.summary,
                    hideAmounts = hideAmounts,
                    onToggleAmounts = { hideAmounts = !hideAmounts },
                )
            }

            item(key = "search") {
                SearchBar(query = state.query, onQueryChange = onQueryChange)
            }

            if (notificationPermissionMissing) {
                item(key = "perm-warning") {
                    PermissionWarningBanner(
                        title = if (notificationDisconnected) "通知监听未连接" else "通知读取权限已关闭",
                        subtitle = if (notificationDisconnected) "若未恢复，点此重新开关通知使用权" else "无法读取支付通知，点此开启",
                        tag = "permissionWarning",
                        onClick = onOpenNotificationPermission,
                    )
                }
            }

            if (accessibilityMissing) {
                item(key = "access-warning") {
                    PermissionWarningBanner(
                        title = if (accessibilityDisconnected) "无障碍服务未连接" else "无障碍服务未开启",
                        subtitle = if (accessibilityDisconnected) "点此重新开关 AI 记账的无障碍服务" else "无法识别支付和订单页面，点此开启",
                        tag = "accessibilityWarning",
                        onClick = onOpenAccessibility,
                    )
                }
            }

            if (pendingCount > 0) {
                item(key = "pending") {
                    PendingBanner(count = pendingCount, onClick = onPendingClick)
                }
            }

            if (state.sections.isEmpty()) {
                item(key = "empty") {
                    SoftCard(modifier = Modifier.fillMaxWidth()) {
                        EmptyBlock(
                            emoji = if (state.isSearching) "🔍" else "🧾",
                            title = when {
                                !state.loaded -> "正在加载…"
                                state.isSearching -> "没有匹配的记录"
                                else -> "还没有记录"
                            },
                            hint = if (state.isSearching) "换个关键词试试" else "点下面的 + 记第一笔",
                        )
                    }
                }
            } else {
                state.sections.forEach { section ->
                    // 一天一张卡，卡内用细分割线分行（参考图的排版）
                    item(key = "day-${section.date}") {
                        DayHeader(section, hideAmounts)
                    }
                    item(key = "card-${section.date}") {
                        DayCard(section, hideAmounts, onTxClick)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTopBar(
    month: String,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("我的账本", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextMain)
        if (month.isNotBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(month, fontSize = 12.sp, color = TextSub)
        }
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .testTag("homeSettings")
                .semantics { contentDescription = "设置" }
                .clip(CircleShape)
                .background(Color.White)
                .clickable { onSettingsClick() }
                .padding(10.dp),
        ) { HexagonGlyph(color = TextMain) }
    }
}

@Composable
private fun HomeHeader(
    summary: HomeSummary,
    hideAmounts: Boolean,
    onToggleAmounts: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color(0xFF1749CE), Color(0xFF2968EF), Color(0xFF4779F9)),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            // 用相对尺寸绘制，避免不同密度下渐变和曲线被拉出卡片。
            repeat(18) { index ->
                val shift = index / 17f
                val curve = Path().apply {
                    moveTo(w * (0.30f + shift * 0.36f), -h * 0.03f)
                    cubicTo(w * 0.62f, h * (0.02f + shift * 0.66f),
                        w * 0.82f, h * (0.96f - shift * 0.72f), w * 1.08f, h * (0.9f - shift * 1.2f))
                }
                drawPath(curve, Color.White.copy(alpha = 0.13f), style = Stroke(width = 0.8.dp.toPx()))
            }
        }

        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "今日支出",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .testTag("toggleAmounts")
                        .semantics { contentDescription = if (hideAmounts) "显示金额" else "隐藏金额" }
                        .clip(CircleShape)
                        .clickable { onToggleAmounts() }
                        .padding(4.dp),
                ) {
                    EyeGlyph(color = Color.White.copy(alpha = 0.85f), crossed = hideAmounts)
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = "¥",
                    modifier = Modifier.alignByBaseline(),
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (hideAmounts) "****" else Money.format(summary.todayExpenseCents),
                    modifier = Modifier.alignByBaseline(),
                    color = Color.White,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.16f)),
            )
            Spacer(Modifier.height(12.dp))

            Row {
                HeaderMetric(
                    label = "本月支出",
                    value = if (hideAmounts) "****" else Money.formatWithSymbol(summary.monthExpenseCents),
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.padding(top = 5.dp, end = 18.dp).width(1.dp).height(32.dp)
                    .background(Color.White.copy(alpha = 0.26f)))
                HeaderMetric(
                    label = "本月收入",
                    value = if (hideAmounts) "****" else Money.formatWithSymbol(summary.monthIncomeCents),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun HeaderMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = label, color = Color.White.copy(alpha = 0.88f), fontSize = 12.sp)
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DayHeader(section: DaySection, hideAmounts: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = section.label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextMain,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = if (hideAmounts) "${section.items.size} 笔" else listOfNotNull(
                "支出 ${Money.format(section.expenseCents)}".takeIf { section.expenseCents != 0L },
                "收入 ${Money.format(section.incomeCents)}".takeIf { section.incomeCents != 0L },
            ).joinToString("    "),
            fontSize = 11.sp,
            color = TextSub,
        )
    }
}

@Composable
private fun DayCard(section: DaySection, hideAmounts: Boolean, onTxClick: (Tx) -> Unit) {
    SoftCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        section.items.forEachIndexed { index, tx ->
            TxRow(tx, hideAmounts) { onTxClick(tx) }
            if (index != section.items.lastIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 64.dp, end = 14.dp)
                        .height(1.dp)
                        .background(HairLine),
                )
            }
        }
    }
}

@Composable
private fun TxRow(tx: Tx, hideAmounts: Boolean, onClick: () -> Unit) {
    val subtitle = buildSubtitle(tx)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EmojiBadge(emoji = tx.categoryEmoji, size = 38.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tx.merchant?.takeIf { it.isNotBlank() } ?: tx.categoryName,
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextMain,
                )
                if (tx.source != TxSource.MANUAL) {
                    Spacer(Modifier.width(6.dp))
                    SourceChip(text = tx.source.label())
                }
            }
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 11.sp,
                    color = TextSub,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (hideAmounts) "****" else if (tx.type == TxType.EXPENSE) {
                "-" + Money.format(tx.amountCents)
            } else {
                "+" + Money.format(tx.amountCents)
            },
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (tx.type == TxType.EXPENSE) TextMain else IncomeGreen,
        )
    }
}

@Composable
private fun PendingBanner(count: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BrandBlueSofter)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(BrandBlue),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "$count",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "待确认账单",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = BrandBlueDeep,
            )
            Text(
                text = "核对金额和建议分类后入账",
                fontSize = 11.sp,
                color = TextSub,
            )
        }
        Text(
            text = "去核对  ›",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = BrandBlue,
        )
    }
}

@Composable
private fun SearchBar(query: String, onQueryChange: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MagnifierGlyph(color = TextFaint)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = TextStyle(fontSize = 13.sp, color = TextMain),
            cursorBrush = SolidColor(BrandBlue),
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索分类、商户、备注或金额",
                            fontSize = 13.sp,
                            color = TextFaint,
                        )
                    }
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            Text(
                text = "✕",
                fontSize = 13.sp,
                color = TextSub,
                modifier = Modifier
                    .testTag("searchClear")
                    .clip(RoundedCornerShape(50))
                    .clickable { onQueryChange("") }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun MagnifierGlyph(color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(
            color = color,
            radius = size.minDimension * 0.32f,
            center = Offset(size.width * 0.42f, size.height * 0.42f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.64f, size.height * 0.64f),
            end = Offset(size.width * 0.95f, size.height * 0.95f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** 六边形设置图标，照着参考图做的。 */
@Composable
private fun HexagonGlyph(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val radius = size.minDimension * 0.44f
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val path = Path()
        repeat(6) { index ->
            val angle = Math.toRadians(-90.0 + index * 60.0)
            val x = centerX + (radius * cos(angle)).toFloat()
            val y = centerY + (radius * sin(angle)).toFloat()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round),
        )
        drawCircle(color = color, radius = radius * 0.22f, center = Offset(centerX, centerY))
    }
}

/** 眼睛图标：点击隐藏/显示金额。 */
@Composable
private fun EyeGlyph(color: Color, crossed: Boolean) {
    Canvas(modifier = Modifier.size(15.dp)) {
        val width = size.width
        val height = size.height
        val stroke = 1.3.dp.toPx()
        val path = Path().apply {
            moveTo(0f, height / 2f)
            cubicTo(width * 0.25f, height * 0.12f, width * 0.75f, height * 0.12f, width, height / 2f)
            cubicTo(width * 0.75f, height * 0.88f, width * 0.25f, height * 0.88f, 0f, height / 2f)
            close()
        }
        drawPath(path = path, color = color, style = Stroke(width = stroke))
        drawCircle(color = color, radius = height * 0.15f, center = Offset(width / 2f, height / 2f))
        if (crossed) {
            drawLine(
                color = color,
                start = Offset(width * 0.12f, height * 0.88f),
                end = Offset(width * 0.88f, height * 0.12f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun buildSubtitle(tx: Tx): String {
    val time = DateLabels.time(tx.occurredAt, ZoneId.systemDefault())
    val category = tx.categoryName.takeIf { !tx.merchant.isNullOrBlank() }
    val note = tx.note?.takeIf { it.isNotBlank() }
    return listOfNotNull(category, time, tx.accountName, note).joinToString(" · ")
}

private fun TxSource.label(): String = when (this) {
    TxSource.MANUAL -> "手动"
    TxSource.NOTIFICATION -> "自动"
    TxSource.IMPORT -> "导入"
}
/** 通知使用权被关掉时的红色提醒：自动记账此刻是停摆的。 */
@Composable
private fun PermissionWarningBanner(
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clip(RoundedCornerShape(16.dp))
            .background(AlertRed.copy(alpha = 0.10f))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = "⚠️", fontSize = 16.sp)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = AlertRed,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = TextSub,
            )
        }
        Text(text = "去开启", fontSize = 12.sp, color = AlertRed)
    }
}

package com.aiaccounting.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aiaccounting.core.DateLabels
import com.aiaccounting.core.Money
import com.aiaccounting.data.local.CategoryEntity
import com.aiaccounting.domain.MerchantMatcher
import com.aiaccounting.domain.Tx
import com.aiaccounting.domain.TxType
import com.aiaccounting.ui.components.EmojiBadge
import com.aiaccounting.ui.entry.CategoryGrid
import com.aiaccounting.ui.theme.AlertRed
import com.aiaccounting.ui.theme.BrandBlue
import com.aiaccounting.ui.theme.BrandBlueDeep
import com.aiaccounting.ui.theme.BrandBlueSofter
import com.aiaccounting.ui.theme.IncomeGreen
import com.aiaccounting.ui.theme.TextFaint
import com.aiaccounting.ui.theme.TextMain
import com.aiaccounting.ui.theme.TextSub
import java.time.ZoneId

/**
 * 待确认收件箱：通知捕捉进来的记录先落在这里，人工点一下才进正式账本。
 * 一条错账比十条漏账更伤信任，所以不做「零确认」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxSheet(
    pending: List<Tx>,
    categories: List<CategoryEntity>,
    onConfirm: (Long, Long?, Boolean) -> Unit,
    onIgnore: (Long) -> Unit,
    onOpenPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingId by remember { mutableStateOf<Long?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                text = "待确认",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextMain,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (pending.isEmpty()) {
                    "暂时没有捕捉到新的账。去系统设置里开启「通知使用权」，之后微信/支付宝的支付通知会自动进来。"
                } else {
                    "共 ${pending.size} 笔待核对。点蓝色分类可以修改，点 ✓ 直接入账。"
                },
                fontSize = 12.sp,
                color = TextSub,
                lineHeight = 18.sp,
            )

            Spacer(Modifier.height(16.dp))

            pending.forEach { tx ->
                PendingRow(
                    tx = tx,
                    onEdit = { editingId = tx.id },
                    onConfirm = { onConfirm(tx.id, null, false) },
                    onIgnore = { onIgnore(tx.id) },
                )
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(BrandBlueSofter)
                    .clickable { onOpenPermission() }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "通知读取权限",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BrandBlueDeep,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "小米手机在「设置 → 通知与控制中心 → 通知使用权」里开启",
                        fontSize = 11.sp,
                        color = TextFaint,
                    )
                }
                Text(text = "去设置", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = BrandBlue)
            }

            Spacer(Modifier.height(12.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BrandBlueSofter)
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "关闭", fontSize = 14.sp, color = BrandBlueDeep, fontWeight = FontWeight.Medium)
            }
        }
    }
    pending.firstOrNull { it.id == editingId }?.let { tx ->
        Dialog(onDismissRequest = { editingId = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CategoryReview(
                tx = tx,
                categories = categories.filter { it.kind == tx.type.name },
                onCancel = { editingId = null },
                onConfirm = { category, learn ->
                    onConfirm(tx.id, category, learn)
                    editingId = null
                },
            )
        }
    }
}

@Composable
internal fun CategoryReview(
    tx: Tx,
    categories: List<CategoryEntity>,
    onCancel: () -> Unit,
    onConfirm: (Long, Boolean) -> Unit,
) {
    var selected by remember(tx.id, tx.categoryId) { mutableStateOf(tx.categoryId) }
    var learn by remember(tx.id) { mutableStateOf(true) }
    val canLearn = selected != tx.categoryId && !MerchantMatcher.isGeneric(tx.merchant)
    val category = categories.firstOrNull { it.id == selected }
    Column(
        modifier = Modifier.fillMaxWidth(0.93f)
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("核对分类", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
            Spacer(Modifier.width(12.dp))
            val parent = categories.firstOrNull { it.id == category?.parentId }
            Text(
                listOfNotNull(parent?.name, category?.name).joinToString(" / "),
                fontSize = 13.sp, fontWeight = FontWeight.Medium, color = BrandBlueDeep,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            listOfNotNull(tx.merchant, tx.accountName, Money.formatWithSymbol(tx.amountCents)).joinToString(" · "),
            fontSize = 13.sp, color = TextSub,
        )
        CategoryGrid(categories, selected) { selected = it }
        if (canLearn) {
            Row(
                Modifier.fillMaxWidth().clickable { learn = !learn }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = learn, onCheckedChange = null)
                Spacer(Modifier.width(8.dp))
                Text("记住这家商户的分类", color = TextSub, fontSize = 13.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text("取消", color = TextSub) }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = { onConfirm(selected, canLearn && learn) },
                enabled = category != null,
                modifier = Modifier.background(BrandBlue, RoundedCornerShape(22.dp)),
            ) {
                Text("确认入账", color = Color.White, modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
    }
}

@Composable
private fun PendingRow(tx: Tx, onEdit: () -> Unit, onConfirm: () -> Unit, onIgnore: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EmojiBadge(emoji = tx.categoryEmoji, size = 38.dp)
        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f).clickable(onClick = onEdit)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tx.merchant?.takeIf { it.isNotBlank() } ?: tx.categoryName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextMain,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOfNotNull(tx.parentCategoryName, tx.categoryName).joinToString(" / ") + "  ›",
                fontSize = 12.sp,
                color = BrandBlueDeep,
                maxLines = 1,
            )
            Text(
                text = "${DateLabels.time(tx.occurredAt, ZoneId.systemDefault())} · ${tx.accountName}",
                fontSize = 11.sp,
                color = TextSub,
                maxLines = 1,
            )
        }

        Text(
            text = if (tx.type == TxType.EXPENSE) "-" + Money.format(tx.amountCents) else "+" + Money.format(tx.amountCents),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (tx.type == TxType.EXPENSE) TextMain else IncomeGreen,
        )

        Spacer(Modifier.width(10.dp))

        CircleAction(
            text = "✓",
            background = BrandBlue,
            textColor = Color.White,
            onClick = onConfirm,
        )
        Spacer(Modifier.width(6.dp))
        CircleAction(
            text = "✕",
            background = BrandBlueSofter,
            textColor = AlertRed,
            onClick = onIgnore,
        )
    }
}

@Composable
private fun CircleAction(
    text: String,
    background: Color,
    textColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(background)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, fontSize = 14.sp, color = textColor, fontWeight = FontWeight.SemiBold)
    }
}

package com.localdiary.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localdiary.app.R
import com.localdiary.app.data.DIARY_DATES
import com.localdiary.app.ui.DiaryIconButton
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DropdownLabel
import com.localdiary.app.ui.format
import java.time.YearMonth

private const val MONTHS_PER_ROW = 4
private val YEARS = (DIARY_DATES.start.year..DIARY_DATES.endInclusive.year).toList()

/** 손가락으로 누르기 쉬운 가장 작은 크기. */
private val TOUCH = 48.dp

/** 연도와 달 사이. */
private val YEAR_GAP = 8.dp

/** 동그라미의 지름은 글자 크기의 이만큼이다. "12월"이 들어간다. */
private const val CIRCLE_PER_MONTH = 2.7f

/** 연·월 바로 가기(R27). 달을 누르면 바로 [onPick]을 부른다. [viewed]는 달력이 보여주는 달이다. */
@Composable
fun MonthPicker(viewed: YearMonth, thisMonth: YearMonth, onPick: (YearMonth) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { MonthChooser(viewed, thisMonth, onPick) },
        confirmButton = { DiaryTextButton(stringResource(R.string.close), onDismiss) },
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}

/** 연도를 정하고 달을 고르는 창의 내용. 날짜를 고르는 창도 함께 쓴다. 높이가 [minHeight]보다 작으면 줄 사이를 벌려 채운다. */
@Composable
fun MonthChooser(
    viewed: YearMonth,
    thisMonth: YearMonth,
    onPick: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 0.dp,
) {
    var year by rememberSaveable { mutableIntStateOf(viewed.year) }
    var choosingYear by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        val rows = 12 / MONTHS_PER_ROW
        val sizes = monthSizes(maxWidth / MONTHS_PER_ROW)
        val rowHeight = maxOf(sizes.outerRing, TOUCH, (minHeight - TOUCH - YEAR_GAP) / rows)
        // 화면을 나눠 써서 낮으면 안에서 스크롤한다. [닫기]는 늘 보인다.
        Column(Modifier.verticalScroll(rememberScrollState())) {
            YearRow(year, choosingYear, onChange = { year = it }, onToggle = { choosingYear = !choosingYear })
            // 달과 연도 목록을 오갈 때 창의 크기가 바뀌지 않게 한다.
            Box(Modifier.padding(top = YEAR_GAP).fillMaxWidth().height(rowHeight * rows)) {
                if (choosingYear) {
                    YearList(year) {
                        year = it
                        choosingYear = false
                    }
                } else {
                    MonthGrid(year, viewed, thisMonth, sizes, rowHeight, onPick)
                }
            }
        }
    }
}

/** 글자가 커지면 동그라미도 커지되 칸을 넘지 않는다. */
@Composable
private fun monthSizes(cellWidth: Dp): DaySizes {
    val wanted = with(LocalDensity.current) { 16.sp.toDp() } * CIRCLE_PER_MONTH
    return DaySizes.fit(wanted, cellWidth)
}

@Composable
private fun YearRow(year: Int, choosing: Boolean, onChange: (Int) -> Unit, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // 목록에서 고르는 동안에는 화살표로 바꿀 것이 없다.
        Box(Modifier.size(TOUCH)) {
            if (!choosing) {
                DiaryIconButton(
                    R.drawable.ic_previous,
                    stringResource(R.string.previous_year),
                    onClick = { onChange(year - 1) },
                    enabled = year > YEARS.first(),
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            DropdownLabel(
                stringResource(R.string.year, year),
                MaterialTheme.typography.titleMedium,
                actionLabel = stringResource(R.string.choose_year),
                onClick = onToggle,
            )
        }
        Box(Modifier.size(TOUCH)) {
            if (!choosing) {
                DiaryIconButton(
                    R.drawable.ic_next,
                    stringResource(R.string.next_year),
                    onClick = { onChange(year + 1) },
                    enabled = year < YEARS.last(),
                )
            }
        }
    }
}

@Composable
private fun MonthGrid(
    year: Int,
    viewed: YearMonth,
    thisMonth: YearMonth,
    sizes: DaySizes,
    rowHeight: Dp,
    onPick: (YearMonth) -> Unit,
) {
    Column {
        for (row in (1..12).chunked(MONTHS_PER_ROW)) {
            Row {
                for (number in row) {
                    val month = YearMonth.of(year, number)
                    MonthCell(month, month == viewed, month == thisMonth, sizes, Modifier.weight(1f).height(rowHeight)) {
                        onPick(month)
                    }
                }
            }
        }
    }
}

/** 날짜 칸과 같은 모양이다. 보고 있는 달은 채움, 이번 달은 강조색 테두리. */
@Composable
private fun MonthCell(
    month: YearMonth,
    viewed: Boolean,
    current: Boolean,
    sizes: DaySizes,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val look = dayLook(selected = viewed, today = current, hasEntries = false, sunday = false)
    val description = listOfNotNull(
        month.format(R.string.month),
        if (current) stringResource(R.string.this_month) else null,
    ).joinToString()
    Box(
        modifier = modifier
            .selectable(
                selected = viewed,
                interactionSource = null,
                indication = ripple(bounded = false, radius = sizes.outerRing / 2),
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(sizes.outerRing).dayMarks(look, sizes), contentAlignment = Alignment.Center) {
            Text(
                month.format(R.string.month_only),
                // 위의 설명에 달이 들어 있다.
                modifier = Modifier.clearAndSetSemantics { },
                color = with(MaterialTheme.colorScheme) { if (viewed) onPrimary else onSurface },
                fontSize = with(LocalDensity.current) { (sizes.circle / CIRCLE_PER_MONTH).toSp() },
                fontWeight = if (look.bold) FontWeight.Bold else FontWeight.Normal,
                softWrap = false,
                maxLines = 1,
            )
        }
    }
}

/** 1900년부터 2100년까지. 보던 연도가 보이는 자리에서 열린다. */
@Composable
private fun YearList(year: Int, onPick: (Int) -> Unit) {
    val list = rememberLazyListState((year - YEARS.first() - 1).coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxWidth(), state = list) {
        items(YEARS) { each ->
            val selected = each == year
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TOUCH)
                    .selectable(selected = selected, onClick = { onPick(each) }),
                contentAlignment = Alignment.Center,
            ) {
                val colors = MaterialTheme.colorScheme
                Text(
                    stringResource(R.string.year, each),
                    modifier = (if (selected) Modifier.background(colors.primary, CircleShape) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    color = if (selected) colors.onPrimary else colors.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

package com.killswitch.sheer.ui

import android.text.format.DateFormat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.DateTimeLogic
import com.killswitch.sheer.DateTimeLogic.Value
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a page's date or time field asks for: the engine's kind, what it holds now (may be empty), its limits, and its step. */
class DateSpec(val type: Int, val value: String?, val min: String?, val max: String?, val step: String?) {
    fun lo(): Value? = DateTimeLogic.parse(type, min)
    fun hi(): Value? = DateTimeLogic.parse(type, max)

    /** What the picker opens on: the field's value, else now, moved inside the page's limits. */
    fun start(): Value {
        val v = DateTimeLogic.parse(type, value)
            ?: DateTimeLogic.now().let { if (type == DateTimeLogic.WEEK) DateTimeLogic.weekStart(it) else it }
        return DateTimeLogic.clamp(type, v, lo(), hi())
    }

    fun title(): String = when (type) {
        DateTimeLogic.DATE -> "Pick a date"
        DateTimeLogic.MONTH -> "Pick a month"
        DateTimeLogic.WEEK -> "Pick a week"
        DateTimeLogic.TIME -> "Pick a time"
        else -> "Pick a date and time"
    }
}

private val GRID_H = 262.dp

/** The picker body: a month calendar for dates and weeks, a month grid for months, steppers for the time. Shown inside the question dialog. */
@Composable
fun DatePicker(spec: DateSpec, value: Value, onChange: (Value) -> Unit) {
    val lo = remember(spec) { spec.lo() }
    val hi = remember(spec) { spec.hi() }
    val type = spec.type
    Column(Modifier.fillMaxWidth()) {
        if (type == DateTimeLogic.MONTH) {
            MonthPane(value, lo, hi, onChange)
        } else if (type != DateTimeLogic.TIME) {
            CalendarPane(type, value, lo, hi, onChange)
        }
        if (type == DateTimeLogic.TIME || type == DateTimeLogic.DATETIME) {
            if (type == DateTimeLogic.DATETIME) Spacer(Modifier.height(14.dp))
            TimePane(value, DateTimeLogic.minuteStep(spec.step), onChange)
        }
    }
}

@Composable
private fun CalendarPane(type: Int, value: Value, lo: Value?, hi: Value?, onChange: (Value) -> Unit) {
    var mode by remember { mutableIntStateOf(0) } // 0 the days, 1 pick a month, 2 pick a year
    var sy by remember { mutableIntStateOf(value.year) }
    var sm by remember { mutableIntStateOf(value.month) }
    val locale = Locale.getDefault()
    // A week is Monday to Sunday, so its grid starts on Monday whatever the phone's calendar says.
    val firstIso = remember(type) { if (type == DateTimeLogic.WEEK) 1 else DateTimeLogic.isoFirstDay(Calendar.getInstance().firstDayOfWeek) }
    val thisYear = remember { LocalDate.now().year }

    fun step(n: Int) {
        val v = DateTimeLogic.addMonths(Value(sy, sm, 1, 0, 0), n)
        if (v.year in 1..9999) { sy = v.year; sm = v.month }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        NavArrow(180f, mode == 0) { step(-1) }
        Spacer(Modifier.weight(1f))
        PickChip(Month.of(sm).getDisplayName(TextStyle.FULL, locale), mode == 1) { mode = if (mode == 1) 0 else 1 }
        Spacer(Modifier.width(8.dp))
        PickChip(sy.toString(), mode == 2) { mode = if (mode == 2) 0 else 2 }
        Spacer(Modifier.weight(1f))
        NavArrow(0f, mode == 0) { step(1) }
    }
    Spacer(Modifier.height(8.dp))
    Crossfade(Triple(mode, sy, sm), animationSpec = tween(180), label = "calendarBody") { (m, y, mo) ->
        when (m) {
            1 -> MonthGrid(mo, locale, { true }) { sm = it; mode = 0 }
            2 -> {
                val from = minOf((lo?.year ?: (thisYear - 120)).coerceAtLeast(1), y)
                val to = maxOf((hi?.year ?: (thisYear + 20)).coerceAtMost(9999), y)
                YearGrid(y, from, to, lo?.year ?: 1, hi?.year ?: 9999) { sy = it; mode = 0 }
            }
            else -> DayGrid(type, y, mo, value, lo, hi, firstIso, locale, onChange)
        }
    }
}

@Composable
private fun DayGrid(type: Int, y: Int, mo: Int, value: Value, lo: Value?, hi: Value?, firstIso: Int, locale: Locale, onChange: (Value) -> Unit) {
    val lead = DateTimeLogic.lead(y, mo, firstIso)
    val n = DateTimeLogic.daysIn(y, mo)
    val today = remember { LocalDate.now() }
    val week = type == DateTimeLogic.WEEK
    Column(Modifier.fillMaxWidth().height(GRID_H)) {
        Row(Modifier.fillMaxWidth().height(22.dp)) {
            for (i in 0 until 7) {
                val dow = DayOfWeek.of((firstIso - 1 + i) % 7 + 1)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    BasicText(dow.getDisplayName(TextStyle.NARROW, locale), style = ts(12f, Aura.Muted, FontWeight.Bold), maxLines = 1)
                }
            }
        }
        for (r in 0 until 6) {
            val rowStart = r * 7 - lead + 1 // the day number in this row's first cell (0 or less: the month has not started)
            var selectedWeek = false
            if (week) {
                for (c in 0 until 7) {
                    val d = rowStart + c
                    if (d in 1..n && DateTimeLogic.key(DateTimeLogic.WEEK, Value(y, mo, d, 0, 0)) == DateTimeLogic.key(DateTimeLogic.WEEK, value)) selectedWeek = true
                }
            }
            val rowFill by animateColorAsState(if (selectedWeek) Aura.Accent.copy(alpha = .26f) else Color.Transparent, tween(160), label = "weekFill")
            Row(Modifier.fillMaxWidth().height(40.dp).background(rowFill, RoundedCornerShape(20.dp))) {
                for (c in 0 until 7) {
                    val d = rowStart + c
                    if (d < 1 || d > n) {
                        Box(Modifier.weight(1f).height(40.dp))
                    } else {
                        val v = value.copy(year = y, month = mo, day = d)
                        val ok = DateTimeLogic.fits(if (week) DateTimeLogic.WEEK else DateTimeLogic.DATE, v, lo, hi)
                        val sel = !week && value.year == y && value.month == mo && value.day == d
                        val isToday = today.year == y && today.monthValue == mo && today.dayOfMonth == d
                        DayCell(d.toString(), sel, isToday, ok, Modifier.weight(1f)) { onChange(if (week) DateTimeLogic.weekStart(v) else v) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(label: String, selected: Boolean, today: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Aura.Accent else Color.Transparent, tween(160), label = "dayFill")
    Box(modifier.height(40.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(38.dp).background(fill, CircleShape)
                .then(if (today && !selected) Modifier.border(1.5.dp, Aura.Accent, CircleShape) else Modifier)
                .then(if (enabled) Modifier.pressable(onClick) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                label,
                style = ts(15f, if (selected) Aura.OnAccent else if (enabled) Aura.Text else Aura.Muted.copy(alpha = .45f), if (selected) FontWeight.ExtraBold else FontWeight.Medium),
                maxLines = 1,
            )
        }
    }
}

/** Twelve months in four rows of three. Used for picking a month inside the calendar and for the month field itself. */
@Composable
private fun MonthGrid(selected: Int, locale: Locale, enabled: (Int) -> Boolean, onPick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().height(GRID_H)) {
        for (r in 0 until 4) {
            Row(Modifier.fillMaxWidth().weight(1f).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in 0 until 3) {
                    val m = r * 3 + c + 1
                    GridCell(Month.of(m).getDisplayName(TextStyle.SHORT, locale), m == selected, enabled(m), Modifier.weight(1f)) { onPick(m) }
                }
            }
        }
    }
}

@Composable
private fun YearGrid(selected: Int, from: Int, to: Int, okFrom: Int, okTo: Int, onPick: (Int) -> Unit) {
    val rows = remember(from, to) { (from..to).toList().chunked(4) }
    val rowPx = with(LocalDensity.current) { 52.dp.roundToPx() }
    val scroll = rememberScrollState(initial = (((selected - from) / 4) - 2).coerceAtLeast(0) * rowPx)
    Column(Modifier.fillMaxWidth().height(GRID_H).verticalScroll(scroll)) {
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().height(52.dp).padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                r.forEach { y -> GridCell(y.toString(), y == selected, y in okFrom..okTo, Modifier.weight(1f)) { onPick(y) } }
                repeat(4 - r.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MonthPane(value: Value, lo: Value?, hi: Value?, onChange: (Value) -> Unit) {
    var y by remember { mutableIntStateOf(value.year) }
    val locale = Locale.getDefault()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        NavArrow(180f, y > 1) { if (y > 1) y -= 1 }
        Spacer(Modifier.weight(1f))
        BasicText(y.toString(), style = ts(20f, weight = FontWeight.ExtraBold))
        Spacer(Modifier.weight(1f))
        NavArrow(0f, y < 9999) { if (y < 9999) y += 1 }
    }
    Spacer(Modifier.height(8.dp))
    MonthGrid(
        if (value.year == y) value.month else 0, locale,
        { m -> DateTimeLogic.fits(DateTimeLogic.MONTH, Value(y, m, 1, 0, 0), lo, hi) },
    ) { m -> onChange(value.copy(year = y, month = m, day = 1)) }
}

@Composable
private fun TimePane(value: Value, minuteStep: Int, onChange: (Value) -> Unit) {
    val ctx = LocalContext.current
    val is24 = remember { DateFormat.is24HourFormat(ctx) }
    val h = value.hour
    val shown = if (is24) h else if (h % 12 == 0) 12 else h % 12
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Wheel("%02d".format(shown), { onChange(value.copy(hour = DateTimeLogic.stepHour(h, 1, is24))) }, { onChange(value.copy(hour = DateTimeLogic.stepHour(h, -1, is24))) })
        BasicText(":", Modifier.padding(horizontal = 10.dp), style = ts(34f, weight = FontWeight.ExtraBold))
        Wheel(
            "%02d".format(value.minute),
            { onChange(value.copy(minute = DateTimeLogic.stepMinute(value.minute, 1, minuteStep))) },
            { onChange(value.copy(minute = DateTimeLogic.stepMinute(value.minute, -1, minuteStep))) },
        )
        if (!is24) {
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PickChip("AM", h < 12) { if (h >= 12) onChange(value.copy(hour = h - 12)) }
                PickChip("PM", h >= 12) { if (h < 12) onChange(value.copy(hour = h + 12)) }
            }
        }
    }
}

/** A number with a button above and below. Hold a button and it keeps stepping. */
@Composable
private fun Wheel(text: String, onUp: () -> Unit, onDown: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        RepeatButton(-90f, onUp)
        Box(
            Modifier.padding(vertical = 8.dp).width(84.dp).height(64.dp).background(Aura.overlay(.10f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) { BasicText(text, style = ts(36f, weight = FontWeight.ExtraBold)) }
        RepeatButton(90f, onDown)
    }
}

@Composable
private fun RepeatButton(rotate: Float, onTick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tick by rememberUpdatedState(onTick)
    Box(
        Modifier.width(84.dp).height(44.dp).clip(RoundedCornerShape(14.dp)).background(Aura.overlay(.10f))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    tick()
                    val job = scope.launch { delay(420); while (true) { tick(); delay(80) } }
                    tryAwaitRelease()
                    job.cancel()
                })
            },
        contentAlignment = Alignment.Center,
    ) { Icon(Ic.Chevron, Aura.Text, Modifier.size(18.dp).rotate(rotate)) }
}

@Composable
private fun NavArrow(rotate: Float, enabled: Boolean, onClick: () -> Unit) {
    val a by animateFloatAsState(if (enabled) 1f else 0f, tween(160), label = "navArrow")
    Box(
        Modifier.size(44.dp).graphicsLayer { alpha = a }.then(if (enabled) Modifier.pressable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).rotate(rotate)) }
}

@Composable
private fun PickChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Aura.Accent else Aura.overlay(.12f), tween(180), label = "chipFill")
    Box(Modifier.background(fill, RoundedCornerShape(50)).pressable(onClick).padding(horizontal = 14.dp, vertical = 9.dp)) {
        BasicText(label, style = ts(15f, if (selected) Aura.OnAccent else Aura.Text, FontWeight.ExtraBold), maxLines = 1)
    }
}

@Composable
private fun GridCell(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Aura.Accent else Aura.overlay(.08f), tween(160), label = "gridFill")
    Box(
        modifier.fillMaxHeight().background(fill, RoundedCornerShape(16.dp)).then(if (enabled) Modifier.pressable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = ts(15f, if (selected) Aura.OnAccent else if (enabled) Aura.Text else Aura.Muted.copy(alpha = .45f), if (selected) FontWeight.ExtraBold else FontWeight.Medium),
            maxLines = 1,
        )
    }
}

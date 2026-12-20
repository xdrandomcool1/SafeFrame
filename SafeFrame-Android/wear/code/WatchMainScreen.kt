package com.childsafety.engine.watch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchGlance
import com.childsafety.engine.core.watch.WatchSnapshot
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val Midnight = Color(0xFF070914)
private val Mint = Color(0xFF2EE6B8)
private val Blue = Color(0xFF4A7DFF)
private val Violet = Color(0xFF9B5CFF)
private val Rose = Color(0xFFFF4D6D)
private val Ink = Color(0xFF1B1640)
private val Secondary = Color(0xB3FFFFFF)
private val PrimaryBrush = Brush.horizontalGradient(listOf(Blue, Violet))

// --- 4.0 (SOS 2.0): locale-neutral contract fields → localised display strings ---
// The phone sends structured data only (enum names, counts, aliases); every user-facing word
// is localised here on the watch with its own HU/EN resources. No pre-localised string crosses
// the Data Layer.

/** String resource for a SosResponse enum name as displayed in a summary (third person). */
private fun sosResponseLabelRes(name: String?): Int = when (name) {
    "SEEN" -> R.string.sos_response_label_seen
    "CAN_GO" -> R.string.sos_response_label_can_go
    "CANNOT_GO" -> R.string.sos_response_label_cannot_go
    "GOING" -> R.string.sos_response_label_going
    else -> R.string.sos_response_label_seen
}

/**
 * Builds the response summary line from locale-neutral fields, e.g. "2 válasz · Anyuka: Úton van".
 * Returns null when there is no response yet (the caller shows [R.string.sos_no_response]).
 */
@Composable
private fun sosResponseSummary(s: WatchSnapshot): String? {
    if (s.sosResponseCount <= 0 || s.sosLatestResponseName == null) return null
    val alias = s.sosLatestResponseAlias?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.sos_parent_generic)
    val label = stringResource(sosResponseLabelRes(s.sosLatestResponseName))
    return stringResource(R.string.sos_response_summary, s.sosResponseCount, alias, label)
}

/**
 * Builds the primary-claim line from locale-neutral fields.
 * Returns null when there is no claim to show (NONE state or no active incident).
 */
@Composable
private fun sosClaimSummary(s: WatchSnapshot): String? = when (s.sosClaimStateName) {
    "ACCEPTED" -> {
        val alias = s.sosPrimaryAlias?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.sos_parent_generic)
        stringResource(R.string.sos_claim_accepted, alias)
    }
    "PENDING_ONE" -> stringResource(R.string.sos_claim_pending)
    "COMPETING" -> stringResource(R.string.sos_claim_competing, s.sosCompetingCount)
    else -> null
}

/** True when the claim state is COMPETING (drives the red warning colour). */
private fun sosHasCompetingClaims(s: WatchSnapshot): Boolean =
    s.sosClaimStateName == "COMPETING" || s.sosCompetingCount >= 2

/** Wear OS counterpart of the Apple Watch app (Figma 9:3, 9:22, 9:40, 9:57). */
class WatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchStore.load(this)
        // 3.7.6: the tile's "Időt kérek" button opens the minute picker (child only, checked there).
        val pick = savedInstanceState == null && intent?.getBooleanExtra(EXTRA_PICK, false) == true
        setContent { MaterialTheme { WatchRoot(pick) } }
    }

    companion object {
        const val EXTRA_PICK = "pick"
    }
}

@Composable
private fun WatchRoot(pickFirst: Boolean) {
    val context = LocalContext.current
    val snapshot by WatchStore.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { WatchStore.refresh(context) }
    var notice by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(pickFirst) }
    val scope = rememberCoroutineScope()
    val noPhone = stringResource(R.string.no_phone)
    val sent = stringResource(R.string.sent)
    fun send(action: WatchAction) = scope.launch {
        notice = if (WatchStore.send(context, action)) sent else noPhone
    }

    val s = snapshot
    val tint = if (s?.isParent == true) Blue else Mint
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.55f), Midnight)))) {
        when {
            s == null -> Message(stringResource(R.string.waiting))
            !s.paired -> Message(stringResource(R.string.not_paired))
            picking && !s.isParent && s.pendingId == null -> MinutePicker(onSend = { send(WatchAction.Request(it)); picking = false })
            s.isParent -> ParentScreen(s, notice, ::send)
            else -> ChildScreen(s, notice, onAsk = { picking = true })
        }
    }
}

/** 3.7.6: the tile's rule ([WatchGlance]): minutes the phone does not know today show as "–". */
private fun todaysMinutesKnown(s: WatchSnapshot): Boolean =
    WatchGlance.of(s.copy(pendingId = null), System.currentTimeMillis()).hasNumber

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = Color.White, fontSize = 15.sp)
    }
}

@Composable
private fun Ring(progress: Float, size: Int, content: @Composable () -> Unit) {
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = progress,
            modifier = Modifier.fillMaxSize(),
            startAngle = 270f,
            indicatorColor = Mint,
            trackColor = Color.White.copy(alpha = 0.15f),
            strokeWidth = 10.dp
        )
        content()
    }
}

/** 9:22 parent Ma, and 9:3 when a request waits. */
@Composable
private fun ParentScreen(s: WatchSnapshot, notice: String?, send: (WatchAction) -> Unit) {
    val known = todaysMinutesKnown(s)
    val list = rememberScalingLazyListState()
    // These are composable resource reads; hoist them out of the list-scope lambda.
    val responseSummary = sosResponseSummary(s)
    val claimText = sosClaimSummary(s)
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(list) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = list, horizontalAlignment = Alignment.CenterHorizontally) {
            // 4.0 (SOS 2.0): active SOS incident takes priority — banner + inline response chips.
            if (s.hasActiveSos) {
                item {
                    SosIncidentBanner(s)
                }
                item {
                    Text(
                        responseSummary ?: stringResource(R.string.sos_no_response),
                        color = Secondary, fontSize = 13.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    )
                }
                if (claimText != null) {
                    item {
                        Text(
                            claimText,
                            color = if (sosHasCompetingClaims(s)) Rose else Secondary,
                            fontSize = 12.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                        )
                    }
                }
                // Inline response chips — the parent answers without opening the phone app.
                val incidentId = s.sosIncidentId
                if (incidentId != null) {
                    item {
                        Chip(
                            label = { Text(stringResource(R.string.sos_response_seen)) },
                            onClick = { send(WatchAction.SosRespond(incidentId, "SEEN")) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Chip(
                                label = { Text(stringResource(R.string.sos_response_can_go), maxLines = 1) },
                                onClick = { send(WatchAction.SosRespond(incidentId, "CAN_GO")) },
                                colors = ChipDefaults.chipColors(backgroundColor = Color.White),
                                modifier = Modifier.weight(1f)
                            )
                            Chip(
                                label = { Text(stringResource(R.string.sos_response_going), maxLines = 1) },
                                onClick = { send(WatchAction.SosRespond(incidentId, "GOING")) },
                                colors = ChipDefaults.chipColors(backgroundColor = Mint),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    item {
                        Chip(
                            label = { Text(stringResource(R.string.sos_response_cannot_go)) },
                            onClick = { send(WatchAction.SosRespond(incidentId, "CANNOT_GO")) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            val pendingId = s.pendingId
            val pendingMinutes = s.pendingMinutes
            if (pendingId != null && (pendingMinutes != null || s.pendingProtectionPause)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        Text("SAFEFRAME", color = Secondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        if (s.pendingProtectionPause) {
                            Text(stringResource(R.string.asks_pause, s.childName), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.asks_pause_sub), color = Secondary, fontSize = 13.sp)
                        } else {
                            Text(stringResource(R.string.asks, s.childName, pendingMinutes ?: 0), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            s.pendingReason?.let { Text("„$it”", color = Secondary, fontSize = 14.sp) }
                        }
                    }
                }
                item {
                    Chip(
                        label = { Text(stringResource(R.string.approve), color = Ink, fontWeight = FontWeight.SemiBold) },
                        icon = { Icon(painterResource(R.drawable.sf_ic_check), null, tint = Ink) },
                        onClick = { send(WatchAction.Answer(pendingId, approve = true, minutes = null)) },
                        colors = ChipDefaults.chipColors(backgroundColor = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (!s.pendingProtectionPause) {
                    item {
                        Chip(label = { Text(stringResource(R.string.plus15)) }, onClick = { send(WatchAction.Answer(pendingId, approve = true, minutes = 15)) },
                            colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth())
                    }
                }
                item {
                    Chip(label = { Text(stringResource(R.string.deny)) }, onClick = { send(WatchAction.Answer(pendingId, approve = false, minutes = null)) },
                        colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth())
                }
            } else {
                item {
                    Ring(if (known) s.progress else 0f, 110) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (known) "%d:%02d".format(s.usedMinutes / 60, s.usedMinutes % 60) else "–", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Text(s.childName, color = Secondary, fontSize = 12.sp)
                        }
                    }
                }
                s.signalTitle?.let { title ->
                    item {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.12f)).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (s.signalHigh) Rose else Mint))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                s.signalTime?.let { Text(it, color = Secondary, fontSize = 12.sp) }
                            }
                        }
                    }
                }
                item {
                    Chip(label = { Text(stringResource(R.string.plus15)) }, icon = { Icon(painterResource(R.drawable.sf_ic_plus), null) },
                        onClick = { send(WatchAction.Quick("PLUS_15")) }, colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth())
                }
                item {
                    Chip(
                        label = { Text(stringResource(if (s.paused) R.string.pause_end else R.string.pause)) },
                        icon = { Icon(painterResource(R.drawable.sf_ic_pause), null) },
                        onClick = { send(WatchAction.Quick(if (s.paused) "PAUSE_END" else "PAUSE_NOW")) },
                        colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Chip(
                        label = { Text(stringResource(if (s.bedtime) R.string.bedtime_end else R.string.bedtime)) },
                        icon = { Icon(painterResource(R.drawable.sf_ic_moon), null) },
                        onClick = { send(WatchAction.Quick(if (s.bedtime) "BEDTIME_END" else "BEDTIME_NOW")) },
                        colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            notice?.let { item { Text(it, color = Secondary, fontSize = 12.sp, textAlign = TextAlign.Center) } }
        }
    }
}

/**
 * 4.0 (SOS 2.0): red banner on the parent's watch when a child has an active SOS incident.
 * No precise location, no chat text — those stay on the phone.
 */
@Composable
private fun SosIncidentBanner(s: WatchSnapshot) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp)).background(Rose).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            stringResource(R.string.sos_active_title),
            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
        )
        val childLabel = s.sosChildName?.takeIf { it.isNotBlank() }
        if (childLabel != null && s.isParent) {
            Text(
                stringResource(R.string.sos_active_child, childLabel),
                color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp
            )
        }
        if (s.sosActiveCount > 1) {
            Text(
                "+%d".format(s.sosActiveCount - 1),
                color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp
            )
        }
    }
}

/** 9:40 time ring + "Több időt kérek". */
@Composable
private fun ChildScreen(s: WatchSnapshot, notice: String?, onAsk: () -> Unit) {
    val known = todaysMinutesKnown(s)
    Scaffold(timeText = { TimeText() }) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Spacer(Modifier.height(14.dp))

            // 4.0 (SOS 2.0): the child sees their own active incident status on the watch.
            if (s.hasActiveSos) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rose).padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        stringResource(R.string.sos_active_title),
                        color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        sosResponseSummary(s) ?: stringResource(R.string.sos_no_response),
                        color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, textAlign = TextAlign.Center
                    )
                    val claimText = sosClaimSummary(s)
                    if (claimText != null) {
                        Text(
                            claimText,
                            color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, textAlign = TextAlign.Center
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            Ring(if (known) s.progress else 0f, 112) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val left = s.leftMinutes
                    Text(if (!known) "–" else left?.toString() ?: "∞", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(if (!known) R.string.no_data else if (left != null) R.string.minutes_left else R.string.no_limit), color = Secondary, fontSize = 11.sp, textAlign = TextAlign.Center)
                }
            }
            Spacer(Modifier.height(8.dp))
            val pending = s.pendingMinutes
            if (pending != null || s.pendingProtectionPause) {
                Text(
                    if (s.pendingProtectionPause) stringResource(R.string.pause_pending)
                    else stringResource(R.string.request_pending, pending ?: 0),
                    color = Secondary, fontSize = 13.sp, textAlign = TextAlign.Center
                )
            } else {
                Box(
                    Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(20.dp)).background(PrimaryBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Chip(
                        label = { Text(stringResource(R.string.request_more), fontWeight = FontWeight.SemiBold, maxLines = 1) },
                        icon = { Icon(painterResource(R.drawable.sf_ic_clock), null, modifier = Modifier.size(18.dp)) },
                        onClick = onAsk,
                        colors = ChipDefaults.chipColors(backgroundColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            notice?.let { Text(it, color = Secondary, fontSize = 11.sp, textAlign = TextAlign.Center) }
        }
    }
}

/** 9:57: minutes with the rotating crown / bezel (5–120, steps of 5) or the ± buttons. */
@Composable
private fun MinutePicker(onSend: (Int) -> Unit) {
    var value by remember { mutableFloatStateOf(25f) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val minutes = ((value / 5f).roundToInt() * 5).coerceIn(5, 120)
    val less = stringResource(R.string.decrease)
    val more = stringResource(R.string.increase)
    Column(
        Modifier.fillMaxSize()
            .onRotaryScrollEvent { e -> value = (value + e.verticalScrollPixels / 12f).coerceIn(5f, 120f); true }
            .focusRequester(focus)
            .focusable()
            .padding(horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(stringResource(R.string.how_much), color = Secondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { value = (minutes - 5).toFloat().coerceAtLeast(5f) }, colors = ButtonDefaults.secondaryButtonColors(),
                modifier = Modifier.size(ButtonDefaults.SmallButtonSize).semantics { contentDescription = less }) {
                Icon(painterResource(R.drawable.sf_ic_minus_26), null, modifier = Modifier.size(18.dp))
            }
            Text(
                "$minutes", color = Mint, fontSize = 40.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.width(76.dp)
            )
            Button(onClick = { value = (minutes + 5).toFloat().coerceAtMost(120f) }, colors = ButtonDefaults.secondaryButtonColors(),
                modifier = Modifier.size(ButtonDefaults.SmallButtonSize).semantics { contentDescription = more }) {
                Icon(painterResource(R.drawable.sf_ic_plus_26), null, modifier = Modifier.size(18.dp))
            }
        }
        Text(stringResource(R.string.minutes), color = Secondary, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(20.dp)).background(PrimaryBrush), contentAlignment = Alignment.Center) {
            Chip(
                label = { Text(stringResource(R.string.send), fontWeight = FontWeight.SemiBold) },
                icon = { Icon(painterResource(R.drawable.sf_ic_send), null, modifier = Modifier.size(18.dp)) },
                onClick = { onSend(minutes) },
                colors = ChipDefaults.chipColors(backgroundColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

package com.childsafety.engine.limits

import com.childsafety.engine.ui.theme.screenBackground
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.childsafety.engine.ui.child.RequestTimeSheet
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.ui.components.BottomActions
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.theme.SafeFrameTheme
import com.childsafety.engine.ui.theme.Sf

/** Calm "time's up" screen shown over a blocked app. Back always goes to the home screen. */
class BlockActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        FamilyStore.init(this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goHome()
        })
        val reason = runCatching {
            LimitPolicy.Block.valueOf(intent.getStringExtra(EXTRA_REASON) ?: "")
        }.getOrDefault(LimitPolicy.Block.DAILY_LIMIT)

        setContent {
            SafeFrameTheme {
                val state by FamilyStore.state.collectAsStateWithLifecycle()
                val pending = state.requests.any { !it.isProtectionPause && it.isOpen(System.currentTimeMillis()) }
                var asking by remember { mutableStateOf(false) }
                if (asking) RequestTimeSheet(onDismiss = { asking = false })
                Column(Modifier.fillMaxSize().screenBackground()) {
                    Column(
                        Modifier
                            .weight(1f)
                            .statusBarsPadding()
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                            .padding(horizontal = 32.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        // 2.16: the site's arch, with the reason's glyph on a sand disc standing in it.
                        // It rises in once (about 2.7 s), then the screen is still.
                        com.childsafety.engine.ui.components.ArchStage(190.dp, contentDelayMs = 600) {
                            androidx.compose.foundation.layout.Box(
                                Modifier
                                    .padding(bottom = 46.dp)
                                    .size(84.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(com.childsafety.engine.ui.theme.SfPalette.Sand3, com.childsafety.engine.ui.theme.SfPalette.Sand))),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    when (reason) {
                                        LimitPolicy.Block.DOWNTIME -> Icons.Outlined.Bedtime
                                        LimitPolicy.Block.PAUSE -> Icons.Outlined.PauseCircle
                                        LimitPolicy.Block.CATEGORY -> Icons.Outlined.Block
                                        LimitPolicy.Block.SCHOOL -> Icons.Outlined.School
                                        else -> Icons.Outlined.HourglassBottom
                                    },
                                    contentDescription = null,
                                    tint = com.childsafety.engine.ui.theme.SfPalette.PaperInk,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                        com.childsafety.engine.ui.components.RevealHeadline(
                            stringResource(
                                when (reason) {
                                    LimitPolicy.Block.DOWNTIME -> R.string.block_downtime_title
                                    LimitPolicy.Block.PAUSE -> R.string.block_pause_title
                                    LimitPolicy.Block.CATEGORY -> R.string.block_category_title
                                    LimitPolicy.Block.SCHOOL -> R.string.school101_block_title
                                    else -> R.string.block_limit_title
                                }
                            ),
                            style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 35.sp),
                            color = Sf.colors.ink,
                            textAlign = TextAlign.Center,
                            delayMs = 500
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(
                                when {
                                    // 2.10.1: school time first, so an open request does not hide it.
                                    reason == LimitPolicy.Block.SCHOOL -> R.string.school101_block_body
                                    pending -> R.string.block_request_sent
                                    reason == LimitPolicy.Block.CATEGORY -> R.string.block_category_body
                                    else -> R.string.block_body
                                }
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Sf.colors.secondary,
                            textAlign = TextAlign.Center
                        )
                        // 2.7.0: when it is over by itself ("Holnap 0:00-tól", "7:00-kor véget ér").
                        LimitPolicy.unlockAt(state, reason, System.currentTimeMillis())?.let { at ->
                            Spacer(Modifier.height(20.dp))
                            val clock = android.text.format.DateFormat.getTimeFormat(this@BlockActivity).format(java.util.Date(at))
                            val tomorrow = !android.text.format.DateUtils.isToday(at)
                            com.childsafety.engine.ui.components.InfoChip(
                                stringResource(if (tomorrow) R.string.block_unlock_tomorrow else R.string.block_unlock_today, clock),
                                com.childsafety.engine.ui.theme.SfIcons.Clock
                            )
                        }
                    }
                    BottomActions {
                        // 2.10.1: during school time extra minutes would not help, so no ask pill.
                        if (!pending && reason != LimitPolicy.Block.CATEGORY && reason != LimitPolicy.Block.SCHOOL) {
                            PrimaryButton(stringResource(R.string.child_ask_more), { asking = true })
                        }
                        SecondaryButton(stringResource(R.string.block_home), ::goHome)
                        // 2.7.0: help is one tap away on the block screen too; the call is never blocked.
                        SecondaryButton(stringResource(R.string.help_line_title), {
                            runCatching {
                                startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:116111")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }, color = Sf.colors.secondary)
                    }
                }
            }
        }
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        const val EXTRA_REASON = "reason"
    }
}

package com.childsafety.engine.ui

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.PersonPin
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.childsafety.engine.R
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.ui.theme.SfIcons
import java.util.Date

@Composable
fun formatMinutes(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> stringResource(R.string.duration_m, m)
        m == 0 -> stringResource(R.string.duration_h, h)
        else -> stringResource(R.string.duration_hm, h, m)
    }
}

@Composable
fun formatClock(minuteOfDay: Int): String = "%d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

/** "21:40" today, "tegnap 21:40", or a date. */
@Composable
fun formatSignalTime(atMillis: Long): String {
    val context = LocalContext.current
    val time = DateFormat.getTimeFormat(context).format(Date(atMillis))
    return when {
        DateUtils.isToday(atMillis) -> time
        DateUtils.isToday(atMillis + DateUtils.DAY_IN_MILLIS) -> stringResource(R.string.time_yesterday, time)
        else -> DateUtils.formatDateTime(context, atMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
    }
}

@Composable
fun signalLabel(category: SignalCategory): String = stringResource(
    when (category) {
        SignalCategory.BULLYING -> R.string.signal_bullying
        SignalCategory.GROOMING -> R.string.signal_grooming
        SignalCategory.PERSONAL_DATA -> R.string.signal_personal_data
        SignalCategory.SELF_HARM -> R.string.signal_self_harm
        SignalCategory.EXPLICIT_IMAGE -> R.string.signal_explicit_image
        SignalCategory.LIMIT_REACHED -> R.string.signal_limit_reached
        SignalCategory.PROTECTION_OFF -> R.string.signal_protection_off
        SignalCategory.SCREEN_PROTECTION_OFF -> R.string.signal_screen_protection_off
        // 2.10.1: the child's SOS has its own label, not the shared "Jelzés" wording.
        SignalCategory.SOS -> R.string.sos101_signal
    }
)

@Composable
fun signalIcon(category: SignalCategory): ImageVector = when (category) {
    SignalCategory.BULLYING -> SfIcons.Chat
    SignalCategory.GROOMING -> Icons.Outlined.PersonPin
    SignalCategory.PERSONAL_DATA -> SfIcons.Id
    SignalCategory.SELF_HARM -> Icons.Outlined.SupportAgent
    SignalCategory.EXPLICIT_IMAGE -> Icons.Outlined.ImageNotSupported
    SignalCategory.LIMIT_REACHED -> SfIcons.Hourglass
    SignalCategory.PROTECTION_OFF -> Icons.Outlined.Shield
    SignalCategory.SCREEN_PROTECTION_OFF -> Icons.Outlined.Shield
    // 2.10.1: a phone, the same glyph as the child's SOS row: the signal is a call for help, not
    // a topic. Its dot is the serious colour through severityColor (an SOS is always HIGH).
    SignalCategory.SOS -> SfIcons.Phone
}

@Composable
fun severityLabel(severity: Severity): String = stringResource(
    when (severity) {
        Severity.HIGH -> R.string.severity_high
        Severity.MEDIUM -> R.string.severity_medium
        Severity.LOW -> R.string.severity_low
    }
)

@Composable
fun appCategoryLabel(category: AppCategory): String = stringResource(
    when (category) {
        AppCategory.GAME -> R.string.appcat_game
        AppCategory.SOCIAL -> R.string.appcat_social
        AppCategory.VIDEO -> R.string.appcat_video
        AppCategory.AUDIO -> R.string.appcat_audio
        AppCategory.NEWS -> R.string.appcat_news
        AppCategory.IMAGE -> R.string.appcat_image
        AppCategory.PRODUCTIVITY -> R.string.appcat_productivity
        AppCategory.MAPS -> R.string.appcat_maps
    }
)

@Composable
fun minutesPlural(minutes: Int): String = pluralStringResource(R.plurals.minutes, minutes, minutes)

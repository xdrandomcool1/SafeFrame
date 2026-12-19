package com.childsafety.engine.ui.parent

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 3.0.0 (research plan, the Bark pattern): what a signal means and two or three calm next steps,
 * with one sentence to start the conversation. Built from the category alone: the signal never
 * carries the text or the picture, and this card does not pretend to know them.
 */
data class SignalGuide(@StringRes val what: Int, @ArrayRes val steps: Int, @StringRes val ask: Int)

fun signalGuide(category: SignalCategory): SignalGuide = when (category) {
    SignalCategory.BULLYING -> SignalGuide(R.string.guide_bullying_what, R.array.guide_bullying_steps, R.string.guide_bullying_ask)
    SignalCategory.GROOMING -> SignalGuide(R.string.guide_grooming_what, R.array.guide_grooming_steps, R.string.guide_grooming_ask)
    SignalCategory.PERSONAL_DATA -> SignalGuide(R.string.guide_personal_what, R.array.guide_personal_steps, R.string.guide_personal_ask)
    SignalCategory.SELF_HARM -> SignalGuide(R.string.guide_self_harm_what, R.array.guide_self_harm_steps, R.string.guide_self_harm_ask)
    SignalCategory.EXPLICIT_IMAGE -> SignalGuide(R.string.guide_explicit_what, R.array.guide_explicit_steps, R.string.guide_explicit_ask)
    SignalCategory.LIMIT_REACHED -> SignalGuide(R.string.guide_limit_what, R.array.guide_limit_steps, R.string.guide_limit_ask)
    SignalCategory.PROTECTION_OFF -> SignalGuide(R.string.guide_protection_off_what, R.array.guide_protection_off_steps, R.string.guide_protection_off_ask)
    SignalCategory.SCREEN_PROTECTION_OFF -> SignalGuide(R.string.guide_screen_off_what, R.array.guide_screen_off_steps, R.string.guide_screen_off_ask)
    SignalCategory.SOS -> SignalGuide(R.string.guide_sos_what, R.array.guide_sos_steps, R.string.guide_sos_ask)
}

@Composable
fun SignalGuideDialog(signal: SafetySignal, onDismiss: () -> Unit) {
    val guide = signalGuide(signal.category)
    val steps = stringArrayResource(guide.steps)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SfPalette.Sheet,
        titleContentColor = SfPalette.Ink,
        textContentColor = SfPalette.Ink,
        title = { Text(signalLabel(signal.category), color = SfPalette.Ink) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(guide.what), color = SfPalette.Ink2)
                Text(stringResource(R.string.guide_steps_title), color = SfPalette.Ink, fontWeight = FontWeight.SemiBold)
                steps.forEachIndexed { i, step ->
                    Row {
                        Text("${i + 1}.", color = SfPalette.Terra, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(22.dp))
                        Text(step, color = SfPalette.Ink)
                    }
                }
                Text(stringResource(R.string.guide_ask_title), color = SfPalette.Ink, fontWeight = FontWeight.SemiBold)
                Text(stringResource(guide.ask), color = SfPalette.Ink, fontStyle = FontStyle.Italic)
                Text(stringResource(R.string.guide_footer), color = SfPalette.Ink2, style = Sf.label)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.guide_close), color = SfPalette.Ink) }
        }
    )
}

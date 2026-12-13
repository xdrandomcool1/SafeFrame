package com.childsafety.engine.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.childsafety.engine.R

/**
 * The Figma icon set (docs/design/figma-export/icons), generated as vector drawables by
 * tools/convert_svg_to_android_vector.py. Each one keeps Figma's 2 dp stroke at the size named in its suffix
 * (no suffix = the size it has in the Android frames).
 */
object SfIcons {
    val Sun: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_sun)
    val Hourglass: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_hourglass)
    val Hourglass16: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_hourglass_16)
    val Doc: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_doc)
    val Gear: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_gear)
    val Eye: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_eye)
    val Clock: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_clock)
    val Check: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_check)
    val Check16: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_check_16)
    val Plus: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_plus)
    val Plus26: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_plus_26)
    val Minus26: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_minus_26)
    val Pause: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_pause)
    val Moon: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_moon)
    val Chat: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_chat)
    val Chat16: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_chat_16)
    val Id: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_id)
    val Book16: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_book_16)
    val Music16: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_music_16)
    val Send: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_send)
    val Phone: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_phone)
    val Chevron: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_chev)
    val Pin: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.sf_ic_pin)
}

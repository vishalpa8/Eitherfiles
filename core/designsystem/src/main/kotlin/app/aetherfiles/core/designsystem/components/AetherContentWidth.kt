package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import app.aetherfiles.core.designsystem.theme.AetherLayout

/**
 * Fills the width up to [max] and centres what's left, so reading content doesn't stretch across
 * landscape and large screens. Put it on list items rather than the list, so the margins still scroll.
 */
fun Modifier.centeredContentWidth(max: Dp = AetherLayout.MaxContentWidth): Modifier =
    fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = max)
        .fillMaxWidth()

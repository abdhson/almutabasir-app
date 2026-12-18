package io.github.nanomuse.ui.muse

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nanomuse.ui.home.AlmutabasirBrandMark

/** Compatibility wrapper for existing call sites; renders the ALMUTABASIR brand mark. */
@Composable
fun NmBrandMark(size: Dp = 104.dp, modifier: Modifier = Modifier) {
    AlmutabasirBrandMark(size = size, modifier = modifier)
}

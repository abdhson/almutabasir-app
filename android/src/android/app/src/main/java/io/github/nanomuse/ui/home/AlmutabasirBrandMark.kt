package io.github.nanomuse.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.openminis.app.R

/** The APK-sourced Almutabasir mark used by the home header and first-run hand-off. */
@Composable
fun AlmutabasirBrandMark(
    size: Dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Image(
        painter = painterResource(R.drawable.almutabasir_logo_source),
        contentDescription = if (onClick != null) stringResource(R.string.nm_avatar_content_description) else null,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.18f))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    )
}

package com.openminis.app.live

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

@Composable
fun LiveToggle(activity: Activity, modifier: Modifier = Modifier) {
    val controller = remember { LiveController(activity).also { LiveRegistry.controller = it } }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(controller) { controller.onChanged = { tick++ }; onDispose { controller.onChanged = null; if (controller.session != null) controller.stop() } }
    // Read the revision so callbacks invalidate this root overlay even though the
    // controller itself is deliberately not a ViewModel and owns no Compose state.
    val active = controller.state == LiveSession.State.ACTIVE || tick == Int.MIN_VALUE
    Column(modifier = modifier.zIndex(20f).padding(12.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { controller.toggle(activity) }) { Text(if (active) "مباشر · إيقاف" else "جيمني لايف") }
        if (controller.message.isNotBlank() && !active) Text(controller.message, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

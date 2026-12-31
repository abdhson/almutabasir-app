package com.openminis.app.live

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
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
    var pendingConfirmation by remember { mutableStateOf<Pair<LiveProtocol.FunctionCall, () -> Unit>?>(null) }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result -> controller.startAfterProjection(result.resultCode, result.data) }
    DisposableEffect(controller) {
        controller.onChanged = { tick++ }
        controller.requestConfirmation = { call, proceed -> pendingConfirmation = call to proceed }
        onDispose { controller.onChanged = null; controller.requestConfirmation = null; if (controller.session != null) controller.stop() }
    }
    val active = controller.state == LiveSession.State.ACTIVE || tick == Int.MIN_VALUE
    Column(modifier = modifier.zIndex(20f).padding(12.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { controller.toggle(activity) { projectionLauncher.launch(LiveController.projectionIntent(activity)) } }) { Text(if (active) "مباشر · إيقاف" else "جيمني لايف") }
        if (!active) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("صوت"); Switch(checked = controller.audioEnabled, onCheckedChange = { controller.audioEnabled = it; tick++ })
        }
        if (controller.message.isNotBlank() && !active) Text(controller.message, modifier = Modifier.padding(horizontal = 8.dp))
    }
    pendingConfirmation?.let { (call, proceed) ->
        AlertDialog(
            onDismissRequest = { pendingConfirmation = null },
            title = { Text("تأكيد الإجراء") },
            text = { Text("هل تسمح بتنفيذ: ${call.name}؟") },
            confirmButton = { Button(onClick = { pendingConfirmation = null; proceed() }) { Text("تأكيد") } },
            dismissButton = { Button(onClick = { pendingConfirmation = null; controller.session?.sendToolResponse(call, org.json.JSONObject().put("ok", false).put("error", "user_denied")) }) { Text("إلغاء") } },
        )
    }
}

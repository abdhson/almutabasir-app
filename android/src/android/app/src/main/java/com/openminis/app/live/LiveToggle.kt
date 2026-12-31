package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import org.json.JSONObject

@Composable
fun LivePanel(activity: Activity, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { LiveController(context).also { LiveRegistry.controller = it } }
    var tick by remember { mutableIntStateOf(0) }
    var key by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var pendingConfirmation by remember { mutableStateOf<Pair<LiveProtocol.FunctionCall, () -> Unit>?>(null) }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.startAfterProjection(it.resultCode, it.data)
        tick++
    }
    DisposableEffect(controller) {
        controller.onChanged = { tick++ }
        controller.requestConfirmation = { call, proceed -> pendingConfirmation = call to proceed }
        onDispose { controller.onChanged = null; controller.requestConfirmation = null; if (controller.session != null) controller.stop() }
    }
    val active = controller.state == LiveSession.State.ACTIVE || controller.state == LiveSession.State.CONNECTING
    val a11y = com.openminis.app.accessibility.MinisAccessibilityService.getInstance() != null
    val microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(context)
    val canStart = controller.hasIndependentKey() && a11y && overlay && (!controller.audioEnabled || microphone)

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("جيمني لايف", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "إغلاق", tint = MaterialTheme.colorScheme.onBackground) }
            }
            Text("وضع مستقل للتحكم بالشاشة والصوت. لا يستخدم مفتاح الحساب أو Relay أو REST.", color = MaterialTheme.colorScheme.onSurfaceVariant)

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مفتاح Gemini Live المستقل", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("مفتاح Gemini API") },
                        placeholder = { Text("يُحفظ مشفراً على هذا الهاتف") },
                        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { IconButton(onClick = { keyVisible = !keyVisible }) { Icon(if (keyVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "إظهار أو إخفاء") } },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.saveIndependentKey(key); key = ""; tick++ }) { Text("حفظ") }
                        OutlinedButton(onClick = { controller.clearIndependentKey(); key = ""; tick++ }) { Text("مسح") }
                    }
                    Text("الحالة: ${controller.keyStatus()}", color = if (controller.hasIndependentKey()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("حالة الأذونات", style = MaterialTheme.typography.titleMedium)
                    PermissionRow("إمكانية الوصول", a11y) { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    PermissionRow("الظهور فوق التطبيقات", overlay) { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    PermissionRow("الميكروفون", microphone) { activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), LiveController.REQUEST_AUDIO) }
                    PermissionRow("التقاط الشاشة", active) { if (!active) projectionLauncher.launch(LiveController.projectionIntent(activity)) }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("وضع التشغيل", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = controller.audioEnabled, onClick = { controller.audioEnabled = true; tick++ }, label = { Text("صوت + شاشة") })
                        FilterChip(selected = !controller.audioEnabled, onClick = { controller.audioEnabled = false; tick++ }, label = { Text("نص + شاشة فقط") })
                    }
                    SettingRow("اسألني أولاً للأفعال الحساسة", controller.askFirst) { controller.askFirst = it; controller.persistSettings(); tick++ }
                    Text("النموذج: ${controller.model}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("التفكير: ${controller.thinkingLevel.lowercase()} · الخمول: ${controller.inactivityMs / 1000} ثانية", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("الخطة المجانية: 5 جلسات، 5 RPM، 65,000 TPM، 20 RPD. قد تستخدم Google بيانات الخطة المجانية لتحسين الخدمة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Button(onClick = { if (active) controller.stop() else controller.toggle(activity) { projectionLauncher.launch(LiveController.projectionIntent(activity)) }; tick++ }, enabled = active || canStart, modifier = Modifier.fillMaxWidth()) {
                Text(if (active) "إيقاف" else "بدء جيمني لايف")
            }
            if (!canStart && !active) Text("أكمل المفتاح المستقل والأذونات الأساسية للبدء.", color = MaterialTheme.colorScheme.error)
            if (controller.message.isNotBlank()) Text(controller.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
        }
    }
    pendingConfirmation?.let { (call, proceed) ->
        AlertDialog(onDismissRequest = { pendingConfirmation = null }, title = { Text("تأكيد الإجراء") }, text = { Text("هل تسمح بتنفيذ: ${call.name}؟") }, confirmButton = { Button(onClick = { pendingConfirmation = null; proceed() }) { Text("تأكيد") } }, dismissButton = { OutlinedButton(onClick = { pendingConfirmation = null; controller.session?.sendToolResponse(call, JSONObject().put("ok", false).put("error", "user_denied")) }) { Text("إلغاء") } })
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(label); Text(if (granted) "مفعّل" else "مطلوب", color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (!granted) OutlinedButton(onClick = onClick) { Text("فتح") }
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(checked = checked, onCheckedChange = onCheckedChange) }
}

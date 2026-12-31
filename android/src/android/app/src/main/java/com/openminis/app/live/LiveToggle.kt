package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject

@Composable
fun LiveHeaderButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = modifier.height(40.dp),
    ) {
        Text("جيمني لايف", maxLines = 1, color = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
fun LiveActiveStateCard(
    audioEnabled: Boolean,
    microphoneMuted: Boolean,
    onStop: () -> Unit,
    onToggleMicrophone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("● مباشر", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (audioEnabled) OutlinedButton(onClick = onToggleMicrophone) { Text(if (microphoneMuted) "تشغيل الميكروفون" else "كتم الميكروفون") }
            Button(onClick = onStop) { Text("إيقاف") }
        }
    }
}

@Composable
fun LivePanel(activity: Activity, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { (LiveRegistry.controller ?: LiveController(context)).also { LiveRegistry.controller = it } }
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    var key by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var microphoneMuted by remember { mutableStateOf(false) }
    var pendingConfirmation by remember { mutableStateOf<Pair<LiveProtocol.FunctionCall, () -> Unit>?>(null) }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.startAfterProjection(it.resultCode, it.data)
        tick++
    }
    val microphoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    DisposableEffect(controller, owner) {
        controller.onChanged = { tick++ }
        controller.requestConfirmation = { call, proceed ->
            if (pendingConfirmation == null) pendingConfirmation = call to proceed
            else controller.rejectToolCall(call)
        }
        controller.onToolCallsCancelled = { ids ->
        if (pendingConfirmation?.first?.id in ids) pendingConfirmation = null
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            controller.onChanged = null
            controller.requestConfirmation = null
            controller.onToolCallsCancelled = null
        }
    }
    val active = controller.state == LiveSession.State.ACTIVE || controller.state == LiveSession.State.CONNECTING
    val a11y = com.openminis.app.accessibility.MinisAccessibilityService.getInstance() != null
    val microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(context)
    val missingRequirement = when {
        !controller.hasIndependentKey() -> "أضف مفتاح Gemini Live المستقل أولاً."
        !a11y -> "فعّل خدمة إمكانية الوصول للتحكم بالأفعال."
        !overlay -> "اسمح بالظهور فوق التطبيقات لإظهار أدوات التحكم أثناء الجلسة."
        controller.audioEnabled && !microphone -> "اسمح بالميكروفون أو اختر وضع النص + الشاشة فقط."
        else -> null
    }
    val canStart = missingRequirement == null

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tick >= 0) Spacer(Modifier.height(0.dp)) // Observe controller/permission revisions.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("جيمني لايف", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "إغلاق", tint = MaterialTheme.colorScheme.onBackground) }
            }
            Text("وضع مستقل للتحكم بالشاشة والصوت. لا يستخدم مفتاح الحساب أو Relay أو REST.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (active) LiveActiveStateCard(
                audioEnabled = controller.audioEnabled,
                microphoneMuted = microphoneMuted,
                onStop = { controller.stop(); tick++ },
                onToggleMicrophone = { microphoneMuted = controller.toggleMicrophone(); tick++ },
            )

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مفتاح Gemini Live المستقل", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("مفتاح Gemini API") },
                        placeholder = { Text("يُحفظ مشفراً على هذا الهاتف") },
                        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = { IconButton(onClick = { keyVisible = !keyVisible }) { Icon(if (keyVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "إظهار أو إخفاء", tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { if (controller.saveIndependentKey(key)) key = ""; tick++ }, enabled = key.isNotBlank()) { Text("حفظ") }
                        OutlinedButton(onClick = { if (controller.clearIndependentKey()) key = ""; tick++ }) { Text("مسح") }
                    }
                    Text("الحالة: ${controller.keyStatus()}", color = if (controller.hasIndependentKey()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("حالة الأذونات", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    PermissionRow("إمكانية الوصول", a11y) { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    PermissionRow("الظهور فوق التطبيقات", overlay) {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }
                    PermissionRow(
                        "الميكروفون",
                        microphone || !controller.audioEnabled,
                        status = if (!controller.audioEnabled && !microphone) "اختياري في وضع النص" else null,
                        actionLabel = "سماح",
                        onClick = { microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    )
                    PermissionRow(
                        "التقاط الشاشة",
                        active,
                        status = if (active) "مفعّل لهذه الجلسة" else "مطلوب عند بدء الجلسة",
                        actionLabel = "طلب",
                        onClick = { if (!active) controller.toggle(activity) { projectionLauncher.launch(LiveController.projectionIntent(activity)) } },
                    )
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("وضع التشغيل", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = controller.audioEnabled, enabled = !active, onClick = { controller.audioEnabled = true; tick++ }, label = { Text("صوت + شاشة") })
                        FilterChip(selected = !controller.audioEnabled, enabled = !active, onClick = { controller.audioEnabled = false; tick++ }, label = { Text("نص + شاشة فقط") })
                    }
                    SettingRow("اسألني أولاً للأفعال الحساسة", controller.askFirst) { controller.askFirst = it; controller.persistSettings(); tick++ }
                    OutlinedTextField(
                        value = controller.model,
                        onValueChange = { controller.model = it; controller.persistSettings(); tick++ },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("النموذج") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    )
                    Text("مستوى التفكير", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = controller.thinkingLevel == "MINIMAL", onClick = { controller.thinkingLevel = "MINIMAL"; controller.persistSettings(); tick++ }, label = { Text("MINIMAL · أسرع") })
                        FilterChip(selected = controller.thinkingLevel == "LOW", onClick = { controller.thinkingLevel = "LOW"; controller.persistSettings(); tick++ }, label = { Text("LOW · أدوات أدق") })
                    }
                    Text("مهلة الخمول: ${controller.inactivityMs / 1000} ثانية", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Slider(
                        value = controller.inactivityMs.toFloat() / 1000f,
                        onValueChange = { controller.inactivityMs = (it.toLong() * 1000L).coerceIn(30_000L, 600_000L); tick++ },
                        onValueChangeFinished = { controller.persistSettings() },
                        valueRange = 30f..600f,
                        steps = 18,
                    )
                    Text("الخطة المجانية: 5 جلسات متزامنة، 5 RPM، 65,000 TPM، 20 RPD. قد تستخدم Google بيانات الخطة المجانية لتحسين الخدمة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Button(
                onClick = { if (active) controller.stop() else controller.toggle(activity) { projectionLauncher.launch(LiveController.projectionIntent(activity)) }; tick++ },
                enabled = active || canStart,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (active) "إيقاف" else "بدء جيمني لايف") }
            if (!active && missingRequirement != null) Text(missingRequirement, color = MaterialTheme.colorScheme.error)
            if (controller.message.isNotBlank()) Text("الحالة: ${controller.message}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
        }
    }
    pendingConfirmation?.let { (call, proceed) ->
        AlertDialog(
            onDismissRequest = { controller.rejectToolCall(call); pendingConfirmation = null },
            title = { Text("تأكيد الإجراء") },
            text = { Text("هل تسمح بتنفيذ: ${call.name}؟") },
            confirmButton = { Button(onClick = { pendingConfirmation = null; proceed() }) { Text("تأكيد") } },
            dismissButton = { OutlinedButton(onClick = { controller.rejectToolCall(call); pendingConfirmation = null }) { Text("إلغاء") } },
        )
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    status: String? = null,
    actionLabel: String = "فتح",
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = MaterialTheme.colorScheme.onSurface)
            Text(status ?: if (granted) "مفعّل" else "مطلوب", color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) OutlinedButton(onClick = onClick) { Text(actionLabel) }
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(checked = checked, onCheckedChange = onCheckedChange) }
}

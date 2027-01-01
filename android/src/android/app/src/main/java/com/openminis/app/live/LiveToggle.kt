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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.openminis.app.R

@Composable
fun LiveHeaderButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val visible by liveShowButtonState.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val initial = withContext(Dispatchers.IO) { LiveSettingsStore(context).uiPreferences().showGeminiLiveButton }
        liveShowButtonState.value = initial
        loaded = true
    }
    if (loaded && visible != false) {
        Button(
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = modifier.height(40.dp).testTag("live-header-button"),
        ) { Text(stringResource(R.string.live_visibility_label), maxLines = 1, color = MaterialTheme.colorScheme.onPrimary) }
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LivePanel(activity: Activity, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val controller = remember { (LiveRegistry.controller ?: LiveController(context)).also { LiveRegistry.controller = it } }
    val settingsStore = remember(context) { LiveSettingsStore(context) }
    val owner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var tick by remember { mutableIntStateOf(0) }
    var key by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var microphoneMuted by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var modelSearch by remember { mutableStateOf("") }
    var accessibilityTestStatus by remember { mutableStateOf("") }
    var manualModelExpanded by remember { mutableStateOf(false) }
    var diagnosticsExpanded by remember { mutableStateOf(false) }
    var setOfMark by remember { mutableStateOf(true) }
    var muteModelReply by remember { mutableStateOf(false) }
    var captionDisplay by remember { mutableStateOf(LIVE_CAPTION_FLOATING) }
    var clearSpeaker by remember { mutableStateOf(true) }
    var responseGain by remember { mutableStateOf(1f) }

    LaunchedEffect(controller, settingsStore) {
        controller.loadSettings()
        val uiPrefs = withContext(Dispatchers.IO) { settingsStore.uiPreferences() }
        setOfMark = withContext(Dispatchers.IO) { settingsStore.isSetOfMarkEnabled() }
        muteModelReply = uiPrefs.muteModelReply
        captionDisplay = uiPrefs.captionDisplay
        clearSpeaker = uiPrefs.clearSpeaker
        responseGain = uiPrefs.responseGain
        controller.applyUiPreferences(uiPrefs)
        controller.setOfMarkEnabled = setOfMark
    }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.startAfterProjection(it.resultCode, it.data)
        tick++
    }
    val microphoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    DisposableEffect(controller, owner) {
        controller.onChanged = { tick++ }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            controller.onChanged = null
        }
    }

    val active = controller.state == LiveSession.State.ACTIVE
    val sessionInProgress = controller.sessionInProgress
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
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = Color(0xFFFFC542),
        selectedLabelColor = Color(0xFF171717),
        selectedLeadingIconColor = Color(0xFF171717),
        selectedTrailingIconColor = Color(0xFF171717),
    )

    LaunchedEffect(showModelSheet) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tick >= 0) Spacer(Modifier.height(0.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("جيمني لايف", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "إغلاق", tint = MaterialTheme.colorScheme.onBackground) }
            }
            Text("وضع مستقل للتحكم بالشاشة والصوت. لا يستخدم مفتاح الحساب أو Relay أو REST.", color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (active) {
                LiveActiveStateCard(
                    audioEnabled = controller.audioEnabled,
                    microphoneMuted = microphoneMuted,
                    onStop = { controller.stop(); tick++ },
                    onToggleMicrophone = { microphoneMuted = controller.toggleMicrophone(); tick++ },
                )
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("آخر رد مفهوم", style = MaterialTheme.typography.titleMedium)
                        Text(controller.lastReply.ifBlank { "بانتظار التفريغ الصوتي من Gemini…" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (controller.lastInputTranscript.isNotBlank()) Text("ما سمعه النظام: ${controller.lastInputTranscript}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("حالة الأداة: ${controller.toolStatus}", color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else if (sessionInProgress) {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "جارٍ الاتصال بـ Gemini؛ لن يبدأ الصوت أو التقاط الشاشة حتى استلام setupComplete.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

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
                        Button(
                            onClick = { scope.launch { if (controller.saveIndependentKey(key)) key = ""; tick++ } },
                            enabled = key.isNotBlank() && !controller.keyActionLoading && !controller.operationBusy && !sessionInProgress,
                        ) { Text(if (controller.keyActionLoading) "جارٍ الحفظ…" else "حفظ") }
                        OutlinedButton(
                            onClick = { scope.launch { if (controller.clearIndependentKey()) key = ""; tick++ } },
                            enabled = !controller.keyActionLoading && !controller.operationBusy && !sessionInProgress,
                        ) { Text(if (controller.keyActionLoading) "جارٍ المسح…" else "مسح") }
                        if (controller.keyActionLoading) CircularProgressIndicator(modifier = Modifier.height(24.dp))
                    }
                    Text("الحالة: ${controller.keyStatus()}", color = if (controller.hasIndependentKey() && !controller.keyStatus().startsWith("غير صالح") && !controller.keyStatus().startsWith("تجاوز")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { scope.launch { controller.refreshModels() } }, enabled = controller.hasIndependentKey() && !controller.operationBusy && !sessionInProgress) {
                            Text(if (controller.loadingModels) "جارٍ الجلب…" else "تحديث النماذج")
                        }
                        OutlinedButton(onClick = { scope.launch { controller.checkKeyAndConnection() } }, enabled = controller.hasIndependentKey() && !controller.operationBusy && !sessionInProgress) {
                            Text(if (controller.checkingConnection) "جارٍ الفحص…" else "فحص المفتاح والاتصال")
                        }
                    }
                    Text(controller.catalogStatus, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (controller.operationBusy || controller.loadingModels || controller.checkingConnection) CircularProgressIndicator(modifier = Modifier.height(24.dp))
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("حالة الأذونات", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    PermissionRow("إمكانية الوصول", a11y) { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    OutlinedButton(
                        onClick = {
                            accessibilityTestStatus = "جارٍ اختبار التحكم…"
                            scope.launch {
                                val count = withContext(Dispatchers.IO) {
                                    com.openminis.app.accessibility.MinisAccessibilityService.getInstance()?.countVisibleTreeNodes()
                                }
                                accessibilityTestStatus = count?.let { "اختبار التحكم نجح — عدد عناصر الشاشة: $it" }
                                    ?: "فشل اختبار التحكم: خدمة إمكانية الوصول غير متصلة"
                            }
                        },
                        modifier = Modifier.testTag("live-accessibility-test"),
                    ) { Text("اختبار التحكم") }
                    if (accessibilityTestStatus.isNotBlank()) {
                        Text(accessibilityTestStatus, modifier = Modifier.testTag("live-accessibility-test-result"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PermissionRow(
                        "الظهور فوق التطبيقات",
                        overlay,
                        status = if (!overlay && LiveForegroundService.isXiaomiRedmi()) LiveForegroundService.overlayPermissionGuidance(context) else null,
                    ) {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }
                    PermissionRow(
                        "الميكروفون",
                        microphone || !controller.audioEnabled,
                        status = if (!controller.audioEnabled && !microphone) "اختياري في وضع النص" else null,
                        actionLabel = "سماح",
                        onClick = { microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    )
                    PermissionRow("التقاط الشاشة", active, status = if (active) "مفعّل لهذه الجلسة" else if (sessionInProgress) "جارٍ الاتصال؛ لم يبدأ الالتقاط بعد" else "يُطلب تلقائياً عند بدء الجلسة", actionLabel = null, onClick = {})
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("وضع التشغيل", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = controller.audioEnabled, enabled = !sessionInProgress && !controller.isRoboticsTextModel, colors = chipColors, onClick = { controller.audioEnabled = true; tick++ }, label = { Text("صوت + شاشة") })
                        FilterChip(selected = !controller.audioEnabled, enabled = !sessionInProgress, colors = chipColors, onClick = { controller.audioEnabled = false; tick++ }, label = { Text(if (controller.isRoboticsTextModel) "شاشة + تفريغ نصي · robotics" else "نص + شاشة فقط") })
                    }
                    SettingRow("اسألني أولاً للأفعال الحساسة", controller.askFirst) {
                        controller.askFirst = it
                        scope.launch { controller.persistSettings() }
                        tick++
                    }
                    if (!controller.askFirst) {
                        Text("قد ينفذ النموذج الأفعال مباشرةً دون طلب موافقة", color = Color(0xFFB08A45))
                    }
                    Spacer(Modifier.height(8.dp))
                    SettingRow("وضع منع الصدى (إسكات الميكروفون أثناء كلام النموذج)", controller.echoMuteDuringModelSpeech) {
                        controller.echoMuteDuringModelSpeech = it
                        scope.launch { controller.persistSettings() }
                        tick++
                    }
                    SettingRow(
                        stringResource(R.string.live_mute_reply),
                        muteModelReply,
                        switchTag = "live-mute-model-reply",
                    ) { enabled ->
                        muteModelReply = enabled
                        controller.setResponseAudioMuted(enabled)
                    }
                    Text(stringResource(R.string.live_mute_reply_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.live_caption_display_title), style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            LIVE_CAPTION_FLOATING to stringResource(R.string.live_caption_floating),
                            LIVE_CAPTION_NOTIFICATION to stringResource(R.string.live_caption_notification),
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = captionDisplay == value,
                                onClick = { captionDisplay = value; controller.setCaptionDisplay(value) },
                                modifier = Modifier.weight(1f).testTag("live-caption-$value"),
                                label = { Text(label, maxLines = 1) },
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            LIVE_CAPTION_BOTH to stringResource(R.string.live_caption_both),
                            LIVE_CAPTION_OFF to stringResource(R.string.live_caption_off),
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = captionDisplay == value,
                                onClick = { captionDisplay = value; controller.setCaptionDisplay(value) },
                                modifier = Modifier.weight(1f).testTag("live-caption-$value"),
                                label = { Text(label, maxLines = 1) },
                            )
                        }
                    }
                    SettingRow(stringResource(R.string.live_clear_speaker), clearSpeaker, switchTag = "live-clear-speaker") { enabled ->
                        clearSpeaker = enabled
                        controller.setClearSpeaker(enabled)
                    }
                    Text(stringResource(R.string.live_response_gain, (responseGain * 100).toInt()), style = MaterialTheme.typography.titleSmall)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Slider(
                            value = responseGain,
                            onValueChange = { responseGain = it },
                            onValueChangeFinished = { controller.setResponseGain(responseGain) },
                            valueRange = 1f..1.8f,
                            modifier = Modifier.testTag("live-response-gain"),
                        )
                    }
                    SettingRow(
                        "إظهار علامات العناصر",
                        setOfMark,
                        switchTag = "live-set-of-mark-toggle",
                    ) { enabled ->
                        setOfMark = enabled
                        controller.setOfMarkEnabled = enabled
                        scope.launch { controller.persistSettings() }
                        tick++
                    }
                    Text("إذا لم يتوفر AEC، يُفعّل إسكات الميكروفون تلقائياً أثناء كلام النموذج.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text("النموذج المحدد", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = { showModelSheet = true }, enabled = !sessionInProgress && !controller.operationBusy, modifier = Modifier.fillMaxWidth().testTag("live-model-picker")) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(controller.catalog.models.firstOrNull { it.id == controller.model.removePrefix("models/") }?.displayName ?: controller.model)
                                Text("${controller.model} · ${if (controller.isManualModel) "يدوي/تجريبي" else "Live Bidi"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = "اختيار نموذج", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text("مستوى التفكير", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    val thinkingSupported = !controller.isManualModel && !controller.isRoboticsTextModel
                    FilterChip(
                        selected = controller.thinkingLevel == LiveProtocol.THINKING_AUTO,
                        enabled = !sessionInProgress && !controller.operationBusy,
                        modifier = Modifier.fillMaxWidth(),
                        colors = chipColors,
                        onClick = { controller.thinkingLevel = LiveProtocol.THINKING_AUTO; scope.launch { controller.persistSettings() }; tick++ },
                        label = { Text("تلقائي (مستحسن) · بلا thinkingConfig") },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("MINIMAL" to "MINIMAL · أسرع", "LOW" to "LOW · أدوات أدق").forEach { (level, label) ->
                            FilterChip(
                                selected = controller.thinkingLevel == level,
                                enabled = thinkingSupported && !sessionInProgress && !controller.operationBusy,
                                modifier = Modifier.weight(1f),
                                colors = chipColors,
                                onClick = { controller.thinkingLevel = level; scope.launch { controller.persistSettings() }; tick++ },
                                label = { Text(label, maxLines = 1) },
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("MEDIUM" to "MEDIUM · تفكير متوازن", "HIGH" to "HIGH · تفكير أعمق").forEach { (level, label) ->
                            FilterChip(
                                selected = controller.thinkingLevel == level,
                                enabled = thinkingSupported && !sessionInProgress && !controller.operationBusy,
                                modifier = Modifier.weight(1f),
                                colors = chipColors,
                                onClick = { controller.thinkingLevel = level; scope.launch { controller.persistSettings() }; tick++ },
                                label = { Text(label, maxLines = 1) },
                            )
                        }
                    }
                    val timeoutOptionsSeconds = listOf(30, 60, 120, 180, 300, 600)
                    val selectedTimeoutIndex = timeoutOptionsSeconds.indices.minBy { index ->
                        kotlin.math.abs(timeoutOptionsSeconds[index] * 1000L - controller.inactivityMs)
                    }
                    Text("مهلة الخمول: ${timeoutOptionsSeconds[selectedTimeoutIndex]} ثانية", style = MaterialTheme.typography.titleSmall)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Slider(
                            modifier = Modifier.testTag("live-inactivity-slider"),
                            value = selectedTimeoutIndex.toFloat(),
                            onValueChange = { index ->
                                val optionIndex = index.toInt().coerceIn(timeoutOptionsSeconds.indices)
                                controller.inactivityMs = timeoutOptionsSeconds[optionIndex] * 1000L
                                tick++
                            },
                            onValueChangeFinished = { scope.launch { controller.persistSettings() } },
                            valueRange = 0f..timeoutOptionsSeconds.lastIndex.toFloat(),
                            steps = timeoutOptionsSeconds.size - 2,
                            enabled = !sessionInProgress && !controller.operationBusy,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            timeoutOptionsSeconds.forEachIndexed { index, seconds ->
                                val tag = when (index) {
                                    0 -> "live-timeout-min"
                                    timeoutOptionsSeconds.lastIndex -> "live-timeout-max"
                                    else -> "live-timeout-tick-$seconds"
                                }
                                Text("$seconds ث", modifier = Modifier.testTag(tag), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Text("حدود الخطة المجانية:", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("5 جلسات متزامنة", "5 RPM", "65,000 TPM", "20 RPD").forEach { badge ->
                            val badgeContent: @Composable () -> Unit = {
                                Text(badge, modifier = Modifier.background(Color(0xFF273246), MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp), color = Color(0xFFF4C75E), style = MaterialTheme.typography.bodySmall)
                            }
                            if (badge == "5 جلسات متزامنة") badgeContent()
                            else CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { badgeContent() }
                        }
                    }
                    Text("قد تستخدم Google بيانات الخطة المجانية لتحسين الخدمة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("آخر أحداث الاتصال", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { diagnosticsExpanded = !diagnosticsExpanded }) { Text(if (diagnosticsExpanded) "إخفاء" else "عرض") }
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(controller.diagnosticsText())) }) { Text("نسخ التشخيص") }
                    }
                    if (diagnosticsExpanded) {
                        controller.events().forEach { event -> Text(event, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    if (controller.diagnosticError != null) Text(controller.diagnosticError.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            }

            Button(
                onClick = { if (sessionInProgress) controller.stop() else controller.toggle(activity) { projectionLauncher.launch(LiveController.projectionIntent(activity)) }; tick++ },
                enabled = sessionInProgress || (!controller.operationBusy && missingRequirement == null),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (active) "إيقاف" else if (sessionInProgress) "إلغاء الاتصال" else "بدء جيمني لايف") }
            if (!sessionInProgress && missingRequirement != null) Text(missingRequirement, color = MaterialTheme.colorScheme.error)
            if (controller.message.isNotBlank()) Text("الحالة: ${controller.message}", color = if (controller.diagnosticError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(onDismissRequest = { showModelSheet = false }) {
            Column(Modifier.fillMaxWidth().heightIn(max = 650.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("اختيار نموذج Gemini", style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(value = modelSearch, onValueChange = { modelSearch = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("بحث بالاسم أو model id") })
                val filter: (GeminiLiveModel) -> Boolean = { it.displayName.contains(modelSearch, true) || it.id.contains(modelSearch, true) }
                Text("نماذج Live المتوافقة مع BidiGenerateContent (${controller.catalog.liveModels.size})", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                controller.catalog.liveModels.filter(filter).forEach { item ->
                    ModelEntry(item, selected = controller.model.removePrefix("models/") == item.id, selectable = true) {
                        controller.setModel(item.id, manual = false)
                        scope.launch { controller.persistSettings() }
                        showModelSheet = false
                    }
                }
                if (controller.catalog.roboticsModels.isNotEmpty()) {
                    Text("نماذج الروبوتات والنص فقط (${controller.catalog.roboticsModels.size})", style = MaterialTheme.typography.titleMedium)
                    Text("تخرج AUDIO مع تفريغ نصي للرد؛ لا يتاح إدخال الميكروفون، ويُختار سلوك الأدوات وفق مستوى التفكير.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    controller.catalog.roboticsModels.filter(filter).forEach { item ->
                        ModelEntry(item, selected = controller.model.removePrefix("models/") == item.id, selectable = true) {
                            controller.setModel(item.id, manual = false)
                            scope.launch { controller.persistSettings() }
                            showModelSheet = false
                        }
                    }
                }
                Text("نماذج التفريغ الصوتي فقط (${controller.catalog.transcriptionModels.size})", style = MaterialTheme.typography.titleMedium)
                Text("تحوّل الصوت إلى نص، ولا تستخدم للمحادثة أو التحكم بالشاشة عبر Bidi.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                controller.catalog.transcriptionModels.filter(filter).forEach { ModelEntry(it, selected = false, selectable = false, onClick = {}) }
                if (controller.catalog.translationModels.isNotEmpty()) {
                    Text("نماذج الترجمة الصوتية فقط (${controller.catalog.translationModels.size})", style = MaterialTheme.typography.titleMedium)
                    Text("للترجمة الصوتية فقط — ليست للتحكم بالشاشة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    controller.catalog.translationModels.filter(filter).forEach { ModelEntry(it, selected = false, selectable = false, onClick = {}) }
                }
                if (controller.catalog.interactionsModels.isNotEmpty()) {
                    Text("نماذج Live Interactions فقط — لا تدعم BidiGenerateContent (${controller.catalog.interactionsModels.size})", style = MaterialTheme.typography.titleMedium)
                    Text("لا تختَرها في اتصال WebSocket الحالي؛ Gemini Live Duplex يعمل مع واجهة Live Interactions المنفصلة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    controller.catalog.interactionsModels.filter(filter).forEach { ModelEntry(it, selected = false, selectable = false, onClick = {}) }
                }
                Text("نماذج أخرى (للوضع العادي REST فقط) (${controller.catalog.restModels.size})", style = MaterialTheme.typography.titleMedium)
                Text("هذه النماذج غير قابلة للاختيار في WebSocket؛ اختر نموذجاً من قسم Live أعلاه.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                controller.catalog.restModels.filter(filter).forEach { ModelEntry(it, selected = false, selectable = false, onClick = {}) }
                OutlinedButton(onClick = { manualModelExpanded = !manualModelExpanded }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (manualModelExpanded) "إخفاء الإدخال اليدوي" else "متقدم: تجربة اسم نموذج يدوي")
                }
                if (manualModelExpanded) {
                    var manualId by remember(controller.model) { mutableStateOf(controller.model) }
                    OutlinedTextField(value = manualId, onValueChange = { manualId = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("model id يدوي") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                    Text("النموذج اليدوي تجريبي؛ لا نتحقق مسبقاً من دعم Bidi وقد يرفضه الخادم.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        controller.setModel(manualId, manual = true)
                        scope.launch { controller.persistSettings() }
                        showModelSheet = false
                    }, enabled = manualId.isNotBlank()) { Text("استخدام النموذج التجريبي") }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }

}

@Composable
private fun ModelEntry(model: GeminiLiveModel, selected: Boolean, selectable: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .then(if (selectable) Modifier.clickable(onClick = onClick) else Modifier)
            .background(if (selected) Color(0x26FFC542) else Color.Transparent, MaterialTheme.shapes.small)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("${model.displayName}${if (selected) " · محدد" else ""}", color = if (selectable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(model.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (model.inputTokenLimit != null || model.outputTokenLimit != null) {
            Text("السياق: ${model.inputTokenLimit?.let { "${it} input" } ?: "غير متاح"} · الخرج: ${model.outputTokenLimit?.let { "${it} tokens" } ?: "غير متاح"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    status: String? = null,
    actionLabel: String? = "فتح",
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = MaterialTheme.colorScheme.onSurface)
            Text(status ?: if (granted) "مفعّل" else "مطلوب", color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted && actionLabel != null) OutlinedButton(onClick = onClick) { Text(actionLabel) }
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, switchTag: String? = null, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = if (switchTag == null) Modifier else Modifier.testTag(switchTag))
    }
}

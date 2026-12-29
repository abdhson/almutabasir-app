package io.github.nanomuse.ui.developer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openminis.app.R
import io.github.nanomuse.ui.home.MuseTones

private val DeveloperNavyTop = Color(0xFF1B2A45)
private val DeveloperNavyBottom = Color(0xFF0E1729)
private val VerifiedBlue = Color(0xFF1D9BF0)

/** One reusable, localized developer-message bubble used by sign-in and home. */
@Composable
fun DeveloperMessageBubblePopup(
    visible: Boolean,
    message: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    centered: Boolean = false,
) {
    if (centered) {
        if (visible) {
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x66070B12))
                        .safeDrawingPadding()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DeveloperMessageCard(
                        message = message,
                        icon = icon,
                        onDismiss = onDismiss,
                        actionLabel = actionLabel,
                        onAction = onAction,
                        showTail = false,
                        modifier = Modifier.fillMaxWidth(0.9f).widthIn(max = 420.dp),
                        roomy = true,
                    )
                }
            }
        }
    } else {
        AnimatedVisibility(
            visible = visible,
            modifier = modifier,
            enter = slideInVertically(tween(260)) { -it / 3 } + fadeIn(tween(220)) +
                scaleIn(initialScale = 0.96f, animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)),
            exit = slideOutVertically(tween(190)) { -it / 5 } + fadeOut(tween(170)) +
                scaleOut(targetScale = 0.98f, animationSpec = tween(170)),
        ) {
            DeveloperMessageCard(
                message = message,
                icon = icon,
                onDismiss = onDismiss,
                actionLabel = actionLabel,
                onAction = onAction,
                showTail = true,
                modifier = Modifier.fillMaxWidth(),
                roomy = false,
            )
        }
    }
}

@Composable
private fun DeveloperMessageCard(
    message: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    showTail: Boolean,
    modifier: Modifier,
    roomy: Boolean,
) {
    val accent = MuseTones.action
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(modifier = modifier.padding(bottom = if (showTail) 8.dp else 0.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth().shadow(if (roomy) 22.dp else 14.dp, RoundedCornerShape(if (roomy) 26.dp else 22.dp)),
            shape = RoundedCornerShape(if (roomy) 26.dp else 22.dp),
            color = Color.Transparent,
            border = BorderStroke(if (roomy) 1.25.dp else 1.dp, accent.copy(alpha = 0.82f)),
        ) {
            Column(
                modifier = Modifier
                    .background(Brush.verticalGradient(listOf(DeveloperNavyTop, DeveloperNavyBottom)))
                    .padding(if (roomy) 22.dp else 16.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = Color(0xFFF4EEDC), modifier = Modifier.size(if (roomy) 30.dp else 25.dp))
                    Spacer(Modifier.width(if (roomy) 13.dp else 10.dp))
                    DeveloperIdentityHeader(modifier = Modifier.weight(1f), roomy = roomy)
                    IconButton(onClick = onDismiss, modifier = Modifier.size(if (roomy) 40.dp else 34.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.nm_dev_popup_close),
                            tint = Color(0xFFE7E8EB).copy(alpha = 0.92f),
                            modifier = Modifier.size(if (roomy) 21.dp else 18.dp),
                        )
                    }
                }
                Text(
                    text = message,
                    color = Color(0xFFF1F2F5),
                    fontSize = if (roomy) 15.sp else 13.sp,
                    lineHeight = if (roomy) 23.sp else 19.sp,
                    modifier = Modifier.padding(start = if (roomy) 43.dp else 40.dp, end = 4.dp, top = if (roomy) 12.dp else 7.dp),
                )
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.height(if (roomy) 16.dp else 11.dp))
                    Button(
                        onClick = {
                            onDismiss()
                            onAction()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MuseTones.action, contentColor = Color(0xFF142039)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.padding(start = if (roomy) 43.dp else 40.dp),
                    ) {
                        Text(actionLabel, fontWeight = FontWeight.SemiBold, fontSize = if (roomy) 15.sp else 14.sp)
                    }
                }
            }
        }
        if (showTail) {
            Canvas(
                modifier = Modifier
                    .align(if (rtl) Alignment.BottomEnd else Alignment.BottomStart)
                    .padding(horizontal = 20.dp)
                    .size(width = 18.dp, height = 10.dp)
                    .offset(y = 2.dp),
            ) {
                val path = Path().apply {
                    if (rtl) {
                        moveTo(size.width, 0f)
                        lineTo(size.width * 0.18f, 0f)
                        lineTo(size.width * 0.05f, size.height)
                    } else {
                        moveTo(0f, 0f)
                        lineTo(size.width * 0.82f, 0f)
                        lineTo(size.width * 0.95f, size.height)
                    }
                    close()
                }
                drawPath(path, DeveloperNavyBottom)
                drawPath(path, accent.copy(alpha = 0.82f), style = Stroke(width = 1.dp.toPx()))
            }
        }
    }
}

@Composable
private fun DeveloperIdentityHeader(modifier: Modifier = Modifier, roomy: Boolean = false) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.nm_dev_popup_name),
            color = Color(0xFFFFF8E7),
            fontSize = if (roomy) 17.sp else 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(if (roomy) 21.dp else 18.dp)) {
            Icon(Icons.Filled.Verified, contentDescription = null, tint = VerifiedBlue, modifier = Modifier.size(if (roomy) 21.dp else 18.dp))
            Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(if (roomy) 12.dp else 10.dp))
        }
    }
}

/** Compact, non-modal message shared by chat model selection and the Cloud allowance page. */
@Composable
fun BuiltinModelsNotice(
    onContactTikTok: () -> Unit,
    onAddApiKey: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, MuseTones.action.copy(alpha = 0.78f)),
    ) {
        Column(
            modifier = Modifier
                .background(Brush.verticalGradient(listOf(DeveloperNavyTop, DeveloperNavyBottom)))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DeveloperIdentityHeader(modifier = Modifier.weight(1f), roomy = false)
            }
            Text(
                text = stringResource(R.string.nm_builtin_models_unavailable),
                color = Color(0xFFF1F2F5),
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            Button(
                onClick = onContactTikTok,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MuseTones.action, contentColor = Color(0xFF142039)),
                shape = RoundedCornerShape(13.dp),
            ) {
                Text(stringResource(R.string.nm_builtin_models_contact_tiktok), fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onAddApiKey,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Color(0xFFE9D8A6).copy(alpha = 0.72f)),
                shape = RoundedCornerShape(13.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFFF8E7)),
            ) {
                Text(stringResource(R.string.nm_builtin_models_add_api_key), fontWeight = FontWeight.Medium)
            }
        }
    }
}

/** Open a public URL in the user's browser without allowing a missing handler to crash the UI. */
fun openExternalUrlSafely(context: Context, url: String): Boolean = try {
    context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/** A separate UI-only preference file; it never stores provider data or secrets. */
object DeveloperMessagePrefs {
    private const val FILE = "developer_message_ui"
    private const val BACKUP_PENDING = "backup_notice_pending"
    private const val BACKUP_SHOWN = "backup_notice_shown"

    fun markSetupCompleted(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(BACKUP_SHOWN, false)) {
            prefs.edit().putBoolean(BACKUP_PENDING, true).apply()
        }
    }

    fun isBackupNoticePending(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(BACKUP_PENDING, false)

    fun isBackupNoticeShown(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(BACKUP_SHOWN, false)

    fun markBackupNoticeShown(context: Context) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(BACKUP_PENDING, false)
            .putBoolean(BACKUP_SHOWN, true)
            .apply()
    }
}

/** Pure eligibility gate, so setup/resume/stability and one-time semantics stay testable. */
internal fun shouldShowBackupNotice(
    isHome: Boolean,
    isResumed: Boolean,
    isStable: Boolean,
    isPending: Boolean,
    wasShown: Boolean,
): Boolean = isHome && isResumed && isStable && isPending && !wasShown

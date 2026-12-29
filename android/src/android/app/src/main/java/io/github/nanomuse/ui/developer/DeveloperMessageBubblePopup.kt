package io.github.nanomuse.ui.developer

import android.content.Context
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import com.openminis.app.R
import io.github.nanomuse.ui.home.MuseTones

private val DeveloperNavyTop = Color(0xFF1B2A45)
private val DeveloperNavyBottom = Color(0xFF0E1729)
private val VerifiedBlue = Color(0xFF1D9BF0)

/** One reusable, localized developer-message bubble used by both sign-in and home. */
@Composable
fun DeveloperMessageBubblePopup(
    visible: Boolean,
    message: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val accent = MuseTones.action
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(tween(260)) { -it / 3 } +
            fadeIn(tween(220)) +
            scaleIn(initialScale = 0.96f, animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)),
        exit = slideOutVertically(tween(190)) { -it / 5 } + fadeOut(tween(170)) +
            scaleOut(targetScale = 0.98f, animationSpec = tween(170)),
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(14.dp, RoundedCornerShape(22.dp)),
                shape = RoundedCornerShape(22.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.82f)),
            ) {
                Column(
                    modifier = Modifier
                        .background(Brush.verticalGradient(listOf(DeveloperNavyTop, DeveloperNavyBottom)))
                        .padding(start = 15.dp, top = 12.dp, end = 9.dp, bottom = 17.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(icon, contentDescription = null, tint = Color(0xFFF4EEDC), modifier = Modifier.size(23.dp))
                            Canvas(Modifier.size(14.dp).offset(x = 5.dp, y = (-3).dp)) {
                                val gold = accent.copy(alpha = 0.95f)
                                drawLine(gold, start = androidx.compose.ui.geometry.Offset(1f, size.height - 2f), end = androidx.compose.ui.geometry.Offset(size.width - 2f, 2f), strokeWidth = 1.4.dp.toPx())
                                drawLine(gold.copy(alpha = 0.65f), start = androidx.compose.ui.geometry.Offset(4f, size.height), end = androidx.compose.ui.geometry.Offset(size.width, 4f), strokeWidth = 1.dp.toPx())
                            }
                        }
                        Spacer(Modifier.width(11.dp))
                        Box(Modifier.width(1.dp).height(25.dp).background(accent.copy(alpha = 0.48f)))
                        Spacer(Modifier.width(11.dp))
                        Text(
                            text = stringResource(R.string.nm_dev_popup_name),
                            color = Color(0xFFFFF8E7),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(4.dp))
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(18.dp)) {
                            Icon(
                                imageVector = Icons.Filled.Verified,
                                contentDescription = null,
                                tint = VerifiedBlue,
                                modifier = Modifier.size(18.dp),
                            )
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(10.dp),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.nm_dev_popup_close),
                                tint = Color(0xFFE7E8EB).copy(alpha = 0.88f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = message,
                        color = Color(0xFFF1F2F5),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(start = 45.dp, end = 7.dp, top = 6.dp),
                    )
                    if (actionLabel != null && onAction != null) {
                        Spacer(Modifier.height(11.dp))
                        Button(
                            onClick = {
                                onDismiss()
                                onAction()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MuseTones.action,
                                contentColor = Color(0xFF142039),
                            ),
                            shape = RoundedCornerShape(13.dp),
                            modifier = Modifier.padding(start = 45.dp),
                        ) {
                            Text(actionLabel, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            // Small speech tail, mirrored with the active layout direction.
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

package com.example.yisheng.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.yisheng.R
import com.example.yisheng.ui.components.PrimaryButton
import com.example.yisheng.ui.components.SecondaryButton
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors

/** 进入传译页面时确认麦克风权限：已有就直接回调，没有就弹系统的授权框。 */
@Composable
fun RequestMicrophone(onResult: (Boolean) -> Unit) {
    val context = LocalContext.current
    val callback = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        callback.value(granted)
    }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) callback.value(true) else launcher.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/** 传译过程中不让屏幕自动熄灭。 */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** 没有麦克风权限时的说明页。 */
@Composable
fun MicrophoneDenied(onBack: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(Spacing.page), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Icon(Icons.Rounded.MicOff, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(48.dp))
        Spacer(Modifier.padding(top = 20.dp))
        Text(stringResource(R.string.mic_permission_title), style = Type.title, color = colors.textPrimary)
        Spacer(Modifier.padding(top = 8.dp))
        Text(
            stringResource(R.string.mic_permission_desc),
            style = Type.subheadline, color = colors.textSecondary, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.item)) {
            PrimaryButton(stringResource(R.string.open_system_settings), onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            })
            SecondaryButton(stringResource(R.string.back), onClick = onBack)
        }
    }
}

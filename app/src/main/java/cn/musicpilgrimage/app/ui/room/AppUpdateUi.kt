package cn.musicpilgrimage.app.ui.room

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.musicpilgrimage.app.ui.AppBottomSheet
import cn.musicpilgrimage.app.ui.AppConfirmation
import cn.musicpilgrimage.app.update.AppUpdateController
import cn.musicpilgrimage.app.update.AppUpdateManifest
import cn.musicpilgrimage.app.update.AppUpdatePhase
import cn.musicpilgrimage.app.update.AppUpdatePolicy
import cn.musicpilgrimage.app.update.AppUpdateUiState
import cn.musicpilgrimage.app.update.InstallActionResult

@Composable
internal fun AppUpdateHost(
    controller: AppUpdateController,
    state: AppUpdateUiState,
    onFeedback: (message: String, isError: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun launchExternalUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(context, "暂时无法打开浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchInstallFlow(ctx: Context) {
        when (val result = controller.prepareInstall(ctx)) {
            is InstallActionResult.LaunchInstaller -> {
                runCatching { ctx.startActivity(result.intent) }
                    .onFailure {
                        Toast.makeText(ctx, "无法打开系统安装器，请尝试浏览器下载", Toast.LENGTH_SHORT).show()
                    }
            }
            is InstallActionResult.RequestUnknownSources -> {
                runCatching { ctx.startActivity(result.intent) }
                    .onFailure {
                        Toast.makeText(ctx, "请前往系统设置允许「听踪」安装未知应用", Toast.LENGTH_LONG).show()
                    }
            }
            is InstallActionResult.Failed -> {
                Toast.makeText(ctx, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(state.manualFeedback?.id) {
        val feedback = state.manualFeedback ?: return@LaunchedEffect
        onFeedback(feedback.message, feedback.isError)
        controller.consumeManualFeedback(feedback.id)
    }

    LaunchedEffect(state.autoLaunchInstallToken) {
        val token = state.autoLaunchInstallToken
        if (token > 0L) {
            controller.consumeAutoLaunchInstall(token)
            launchInstallFlow(context)
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.onHostResumed(context)?.let { intent ->
                    runCatching { context.startActivity(intent) }
                        .onFailure {
                            Toast.makeText(context, "无法打开系统安装器，请点击立即安装重试", Toast.LENGTH_SHORT).show()
                        }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val manifest = state.availableManifest
    if (manifest != null) {
        AppUpdateSheet(
            visible = state.sheetVisible,
            state = state,
            manifest = manifest,
            onDismiss = controller::dismissSheet,
            onStartDownload = { controller.requestDownload(allowMetered = false) },
            onCancelDownload = controller::cancelDownload,
            onInstall = { launchInstallFlow(context) },
            onSkipVersion = controller::skipAvailableVersion,
            onOpenBrowser = { launchExternalUrl(manifest.fallbackBrowserUrl) },
        )
    }

    if (state.meteredConfirmPending && manifest != null) {
        AppConfirmation(
            title = "使用移动网络下载？",
            message = "当前非 Wi-Fi 网络，新版本安装包约 ${AppUpdatePolicy.formatApkSize(manifest.apkSizeBytes)}，是否继续下载？",
            confirmLabel = "继续下载",
            onConfirm = { controller.requestDownload(allowMetered = true) },
            onDismiss = controller::dismissMeteredConfirm,
            confirmTag = "app-update-metered-confirm",
        )
    }
}

@Composable
internal fun AppUpdateSheet(
    visible: Boolean,
    state: AppUpdateUiState,
    manifest: AppUpdateManifest,
    onDismiss: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onSkipVersion: () -> Unit,
    onOpenBrowser: () -> Unit,
) {
    val sizeLabel = AppUpdatePolicy.formatApkSize(manifest.apkSizeBytes)
    val dateLabel = AppUpdatePolicy.formatPublishedDate(manifest.publishedAt)
    val metaLine = buildString {
        append("v${state.currentVersionName} → v${manifest.versionName} · $sizeLabel")
        if (dateLabel.isNotEmpty()) append(" · $dateLabel")
    }

    AppBottomSheet(
        visible = visible,
        busy = state.mandatory,
        onDismissRequest = onDismiss,
        allowExpandDetent = false,
        lockedHandleDescription = "当前版本需要更新后继续使用",
    ) { _, _ ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 6.dp, bottom = 24.dp)
                .testTag("app-update-sheet"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (state.mandatory) {
                        "REQUIRED UPDATE / v${manifest.versionName}"
                    } else {
                        "UPDATE / v${manifest.versionName}"
                    },
                    fontSize = 11.sp,
                    letterSpacing = 1.6.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (state.mandatory) RoomColors.Red else RoomColors.Muted,
                )
                Text(
                    text = if (state.mandatory) "需要更新到新版本" else "发现新版本",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = RoomColors.Ink,
                )
                Text(
                    text = metaLine,
                    fontSize = 12.sp,
                    color = RoomColors.Muted,
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = RoomColors.Line)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 210.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SwissNumberedHeading("01", "更新内容")
                val notes = manifest.releaseNotes.ifEmpty { listOf("包含体验优化与问题修复。") }
                notes.forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .size(4.dp)
                                .background(RoomColors.Red),
                        )
                        Text(
                            text = line,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = RoomColors.Ink,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            when (val phase = state.phase) {
                is AppUpdatePhase.Downloading -> {
                    val percent = (phase.fraction * 100f).toInt().coerceIn(0, 100)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(RoomColors.Wall)
                            .border(0.5.dp, RoomColors.Line)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "正在下载 · $percent%",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = RoomColors.Ink,
                            )
                            Text(
                                text = "${AppUpdatePolicy.formatApkSize(phase.downloadedBytes)} / ${AppUpdatePolicy.formatApkSize(phase.totalBytes)}",
                                fontSize = 12.sp,
                                color = RoomColors.Muted,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(RoomColors.Line),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(phase.fraction.coerceIn(0.02f, 1f))
                                    .background(RoomColors.Ink),
                            )
                        }
                        if (phase.sourceIndex > 0) {
                            Text(
                                text = "已自动切换至备用下载源（${phase.sourceIndex + 1}/${phase.sourceCount}）",
                                fontSize = 11.sp,
                                color = RoomColors.Muted,
                            )
                        }
                    }
                }

                AppUpdatePhase.Verifying -> {
                    UpdateStatusBanner("正在校验安装包完整性与签名…")
                }

                is AppUpdatePhase.ReadyToInstall -> {
                    UpdateStatusBanner("安装包已下载并校验完成，点击下方按钮立即安装。")
                }

                is AppUpdatePhase.AwaitingUnknownSourcesPermission -> {
                    UpdateStatusBanner("请在系统设置中允许「听踪」安装应用，授权后返回将自动继续安装。")
                }

                AppUpdatePhase.Idle -> Unit
            }

            state.error?.let { errorText ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(RoomColors.Red.copy(alpha = 0.07f))
                        .border(0.5.dp, RoomColors.Red.copy(alpha = 0.28f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = errorText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (state.phase) {
                    AppUpdatePhase.Idle -> {
                        SwissButton(
                            onClick = onStartDownload,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("app-update-primary"),
                            shape = SwissTokens.SharpShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RoomColors.Ink,
                                contentColor = RoomColors.Paper,
                            ),
                        ) {
                            Text("立即更新（$sizeLabel）", fontWeight = FontWeight.Medium)
                        }
                        if (!state.mandatory) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SwissTextButton(
                                        onClick = onDismiss,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("app-update-later"),
                                    ) {
                                        Text("稍后提醒", fontSize = 13.sp, color = RoomColors.Muted)
                                    }
                                    SwissTextButton(
                                        onClick = onSkipVersion,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("app-update-skip"),
                                    ) {
                                        Text("跳过此版本", fontSize = 13.sp, color = RoomColors.Muted)
                                    }
                                }
                                SwissTextButton(
                                    onClick = onOpenBrowser,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier.testTag("app-update-browser"),
                                ) {
                                    Text("浏览器下载", fontSize = 13.sp, color = RoomColors.Ink)
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                SwissTextButton(
                                    onClick = onOpenBrowser,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier.testTag("app-update-browser"),
                                ) {
                                    Text("浏览器下载", fontSize = 13.sp, color = RoomColors.Ink)
                                }
                            }
                        }
                    }

                    is AppUpdatePhase.Downloading -> {
                        if (!state.mandatory) {
                            SwissOutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("app-update-background"),
                                shape = SwissTokens.SharpShape,
                            ) {
                                Text("收起，应用内继续下载")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SwissTextButton(
                                onClick = onCancelDownload,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("app-update-cancel"),
                            ) {
                                Text("取消下载", fontSize = 13.sp, color = RoomColors.Muted)
                            }
                            SwissTextButton(
                                onClick = onOpenBrowser,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text("浏览器下载", fontSize = 13.sp, color = RoomColors.Ink)
                            }
                        }
                    }

                    AppUpdatePhase.Verifying -> {
                        SwissButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = SwissTokens.SharpShape,
                        ) {
                            Text("正在校验安装包…")
                        }
                    }

                    is AppUpdatePhase.ReadyToInstall -> {
                        SwissButton(
                            onClick = onInstall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("app-update-install"),
                            shape = SwissTokens.SharpShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RoomColors.Ink,
                                contentColor = RoomColors.Paper,
                            ),
                        ) {
                            Text("立即安装", fontWeight = FontWeight.Medium)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (state.mandatory) Arrangement.End else Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!state.mandatory) {
                                SwissTextButton(
                                    onClick = onDismiss,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                ) {
                                    Text("稍后安装", fontSize = 13.sp, color = RoomColors.Muted)
                                }
                            }
                            SwissTextButton(
                                onClick = onOpenBrowser,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text("浏览器下载", fontSize = 13.sp, color = RoomColors.Ink)
                            }
                        }
                    }

                    is AppUpdatePhase.AwaitingUnknownSourcesPermission -> {
                        SwissButton(
                            onClick = onInstall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("app-update-open-settings"),
                            shape = SwissTokens.SharpShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RoomColors.Ink,
                                contentColor = RoomColors.Paper,
                            ),
                        ) {
                            Text("前往系统设置授权", fontWeight = FontWeight.Medium)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (state.mandatory) Arrangement.End else Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!state.mandatory) {
                                SwissTextButton(
                                    onClick = onDismiss,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                ) {
                                    Text("稍后安装", fontSize = 13.sp, color = RoomColors.Muted)
                                }
                            }
                            SwissTextButton(
                                onClick = onOpenBrowser,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text("浏览器下载", fontSize = 13.sp, color = RoomColors.Ink)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateStatusBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(RoomColors.Wall)
            .border(0.5.dp, RoomColors.Line)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = RoomColors.Ink,
        )
    }
}

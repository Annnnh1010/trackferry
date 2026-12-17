package com.trackferry.nativeapp.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.trackferry.nativeapp.BuildConfig
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.network.ServerCheck
import com.trackferry.nativeapp.network.ServerGate
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 首次打开、退出登录、设备被移除后的入口（对应网页 Auth.tsx 的 Setup 与 Login，多一步选服务端）：
 * 选服务端 → 没设过密码就先设置 → 输入管理密码 → 进入应用。
 */
@Composable
fun ConnectScreen(app: TrackFerryApp) {
    val config by app.serverConfig.collectAsState()
    val notice by app.signInNotice.collectAsState()
    val found by app.serverDiscovery.servers.collectAsState()
    val scope = rememberCoroutineScope()

    var server by remember { mutableStateOf<ServerCheck.Ready?>(null) }
    var address by remember { mutableStateOf(config.lanUrl.ifBlank { config.wanUrl }) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        app.serverDiscovery.startDiscovery()
        onDispose { app.serverDiscovery.stopDiscovery() }
    }

    fun open(vararg targets: String) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            for (target in targets.filter { it.isNotBlank() }) {
                when (val result = app.apiService.checkServer(target)) {
                    is ServerCheck.Ready -> {
                        server = result
                        error = null
                        break
                    }
                    is ServerCheck.Failed -> error = error ?: result.message
                }
            }
            busy = false
        }
    }

    // 以前连过就直接去输密码，内网不通再试公网
    LaunchedEffect(Unit) {
        if (config.lanUrl.isNotBlank() || config.wanUrl.isNotBlank()) open(config.lanUrl, config.wanUrl)
    }

    val current = server
    BackHandler(enabled = current != null) {
        server = null
        error = null
    }

    ConnectShell {
        notice?.let { ConnectHint(it, bad = true) }
        if (current != null && current.baseUrl.toHttpUrlOrNull()?.let(ServerGate::isPublicCleartext) == true) {
            ConnectHint(PUBLIC_HTTP_WARNING, bad = true)
        }
        when {
            current == null -> {
                ConnectTitle("连接服务端", "TrackFerry 装在 NAS 或电脑上，手机要先连上它。")
                found.forEach { item ->
                    ConnectServerRow(name = item.name, address = item.baseUrl, enabled = !busy) {
                        address = item.baseUrl
                        open(item.baseUrl)
                    }
                }
                if (found.isEmpty()) ConnectHint("正在找同一 Wi-Fi 下的服务端，也可以直接填地址。")
                ConnectField(
                    label = "服务端地址",
                    value = address,
                    onValueChange = { address = it },
                    placeholder = "192.168.1.10:18561",
                    keyboardType = KeyboardType.Uri,
                    onDone = { open(address) },
                )
                error?.let { ConnectHint(it, bad = true) }
                ConnectButton(if (busy) "正在连接…" else "连接", enabled = !busy && address.isNotBlank()) { open(address) }
                if (BuildConfig.DEBUG) {
                    ConnectLink("用虚构数据看看（仅调试版）") { app.updateServerConfig(config.copy(isSandboxMode = true)) }
                }
            }
            current.setupRequired -> SetupForm(app, current) { server = current.copy(setupRequired = false) }
            else -> LoginForm(app, current)
        }
        if (current != null) {
            ConnectLink("换一个服务端") {
                server = null
                error = null
            }
        }
    }
}

@Composable
private fun ColumnScope.SetupForm(app: TrackFerryApp, server: ServerCheck.Ready, onSignInNeeded: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember(server) { mutableStateOf(server.setupCode) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (busy) return
        error = when {
            code.isBlank() -> "请填写初始化码"
            password.length < 8 -> "密码至少 8 位"
            password != again -> "两次输入的密码不一样"
            else -> null
        }
        if (error != null) return
        busy = true
        scope.launch {
            error = app.apiService.setupPassword(server.baseUrl, code, password)
            if (error == null) {
                // 密码已经设好，登录这一步失败就转到登录页，不能再让人设一遍
                val result = app.networkRepository.loginWithPassword(server.baseUrl, password, phoneName())
                if (!result.ok) onSignInNeeded()
            }
            busy = false
        }
    }

    ConnectTitle("设置管理密码", "「${server.name}」还没有管理员。这个密码和小米账号无关。")
    ConnectField(
        label = "初始化码",
        value = code,
        onValueChange = { code = it },
        placeholder = "8 位字母和数字",
        capitalization = KeyboardCapitalization.Characters,
    )
    ConnectHint(
        when {
            server.setupCode.isNotBlank() -> "已经自动填好。"
            server.packaged -> "写在「应用文件」共享目录的 初始化码.txt 里。"
            else -> "在容器启动日志里，也可以在 NAS 上运行 docker exec trackferry /trackferry setup-code 再看一次。"
        },
    )
    ConnectField("管理密码", password, { password = it }, secret = true)
    ConnectField("再输入一次", again, { again = it }, secret = true, onDone = { submit() })
    error?.let { ConnectHint(it, bad = true) }
    ConnectButton(if (busy) "正在保存…" else "设置并进入", enabled = !busy) { submit() }
}

@Composable
private fun ColumnScope.LoginForm(app: TrackFerryApp, server: ServerCheck.Ready) {
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (busy || password.isBlank()) return
        busy = true
        error = null
        scope.launch {
            val result = app.networkRepository.loginWithPassword(
                baseUrl = server.baseUrl,
                password = password,
                deviceName = phoneName(),
                username = username.trim().ifBlank { null },
            )
            if (!result.ok) {
                error = result.error ?: "登录失败"
                password = ""
            }
            busy = false
        }
    }

    ConnectTitle(server.name, server.baseUrl)
    ConnectField(if (server.multiUser) "用户名" else "用户名（只有管理员时可不填）", username, { username = it })
    ConnectField("密码", password, { password = it }, secret = true, onDone = { submit() })
    error?.let { ConnectHint(it, bad = true) }
    ConnectButton(
        if (busy) "正在登录…" else "登录",
        enabled = !busy && password.isNotBlank(),
    ) { submit() }
    val chooseMode by app.openExperienceSheet.collectAsState()
    Text(if (chooseMode) "登录后选择使用模式 · 取消" else "使用模式", color = LocalPalette.current.ink2,
        fontSize = DesignTokens.TypeSize.body, modifier = Modifier.clickable(enabled = !busy) {
            if (chooseMode) app.consumeExperience() else app.openExperience()
        }.padding(vertical = DesignTokens.Layout.spaceMdDp))
    ConnectHint(
        if (server.multiUser) "忘记密码：成员可请管理员重置；管理员可在 NAS 上运行 docker exec trackferry /trackferry reset-admin 重设。"
        else "忘记密码：在 NAS 上运行 docker exec trackferry /trackferry reset-admin，再用它给出的新初始化码重设。",
    )
}

/** 服务端设备列表里显示的名字，登录后可以在设置里改。 */
private fun phoneName(): String {
    val model = Build.MODEL.orEmpty().trim()
    val maker = Build.MANUFACTURER.orEmpty().trim()
    return when {
        model.isBlank() -> "Android 手机"
        maker.isBlank() || model.startsWith(maker, ignoreCase = true) -> model
        else -> "$maker $model"
    }.take(40)
}

@Composable
private fun ConnectShell(content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    Box(modifier = Modifier.fillMaxSize().background(palette.bg), contentAlignment = Alignment.BottomCenter) {
        Column(
            modifier = Modifier
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .widthIn(max = DesignTokens.Layout.controlPlayMaxWidthDp + DesignTokens.Layout.playerCoverDp)
                .fillMaxWidth()
                .padding(horizontal = DesignTokens.Layout.chipRadiusDp, vertical = DesignTokens.Layout.controlMainIconDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
        ) {
            Image(
                painter = painterResource(R.drawable.fish_idle),
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(DesignTokens.Layout.playerCoverDp * 2),
            )
            content()
        }
    }
}

@Composable
private fun ConnectTitle(title: String, lead: String) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
        Text(
            title,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.displayLarge,
            lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
            fontWeight = FontWeight.SemiBold,
        )
        Text(lead, color = palette.ink2, fontSize = DesignTokens.TypeSize.body, lineHeight = DesignTokens.TypeSize.bodyLineHeight)
    }
}

@Composable
private fun ConnectHint(text: String, bad: Boolean = false) {
    val palette = LocalPalette.current
    Text(
        text,
        color = if (bad) palette.bad else palette.ink3,
        fontSize = DesignTokens.TypeSize.caption,
        lineHeight = DesignTokens.TypeSize.captionLineHeight,
    )
}

@Composable
private fun ConnectServerRow(name: String, address: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.panel)
            .border(DesignTokens.Glass.borderWidth, palette.lineSoft, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.dockBottomMarginDp),
    ) {
        Text(name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
        Text(address, color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
    }
}

@Composable
private fun ConnectField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    onDone: (() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
    Column {
        Text(label, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DesignTokens.Layout.searchBoxHeightDp)
                .clip(shape)
                .background(palette.panel)
                .border(DesignTokens.Glass.borderWidth, palette.line, shape)
                .padding(horizontal = DesignTokens.Layout.gutterDp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    capitalization = capitalization,
                    autoCorrectEnabled = false,
                    keyboardType = if (secret) KeyboardType.Password else keyboardType,
                    imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
                textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                cursorBrush = SolidColor(palette.stone),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}

@Composable
private fun ConnectButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DesignTokens.Layout.searchBoxHeightDp)
            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
            .background(if (enabled) palette.stone else palette.stone.copy(alpha = 0.45f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ColumnScope.ConnectLink(text: String, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .heightIn(min = DesignTokens.Layout.chipHeightDp)
            .clickable(onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.gutterDp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
    }
}

/** 公网明文地址的提醒，连接页和「服务端地址」设置共用。 */
internal const val PUBLIC_HTTP_WARNING = "这是公网 HTTP 地址，没有加密：密码、登录凭据和播放记录在路上可能被人看到。能配 HTTPS（反代或飞牛远程）尽量配。"

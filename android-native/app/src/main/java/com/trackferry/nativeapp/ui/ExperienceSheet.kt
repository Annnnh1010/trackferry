package com.trackferry.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.model.ClientMeInfo
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun IdentityGate(app: TrackFerryApp) {
    val failed by app.identityError.collectAsState()
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp, Alignment.CenterVertically)) {
        Text(if (failed) "暂时无法确认播放权限" else "正在连接…", color = LocalPalette.current.ink,
            fontSize = DesignTokens.TypeSize.body)
        if (failed) {
            SubActionPill("重试", accent = true) { app.refreshCurrentMe() }
            SubActionPill("退出登录") { app.signOut() }
        }
    }
}

@Composable
internal fun ListenOption(label: String, hint: String = "", chosen: Boolean? = null, enabled: Boolean = true,
    tag: String? = null, action: () -> Unit) {
    val palette = LocalPalette.current
    val layout = DesignTokens.Layout
    val font = TextStyle(fontSize = DesignTokens.TypeSize.body)
    val marked = if (tag != null) Modifier.spec(tag, layout.chipRadiusDp, font, layout.gutterDp, layout.gutterDp) else Modifier
    SheetOptionRow(selected = chosen == true, modifier = marked
        .heightIn(min = layout.listenOptionHeightDp)
        .semantics { if (chosen != null) selected = chosen }
        .clickable(enabled = enabled, role = if (chosen == null) Role.Button else Role.RadioButton, onClick = action)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = font, color = if (enabled) palette.ink else palette.ink2)
            if (hint.isNotBlank()) Text(hint, fontSize = DesignTokens.TypeSize.caption, color = palette.ink2)
        }
    }
}

@Composable
internal fun ExperienceSheetContent(app: TrackFerryApp, me: ClientMeInfo, onSaved: () -> Unit,
    onOpenMembers: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val busy by app.writingMode.collectAsState()
    var mode by remember(me.experienceMode) { mutableStateOf(me.experienceMode) }
    var error by remember { mutableStateOf("") }
    if (me.experienceMode == "legacy") {
        Text("请先更新服务端", color = LocalPalette.current.ink, fontSize = DesignTokens.TypeSize.body)
        return
    }
    if (!me.canChangeMode) return
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        ListenOption("纯听模式", "只在这台设备上听歌", mode == "local_player", !busy, "listen.mode.local") { mode = "local_player" }
        ListenOption("全功能模式", "使用账号已获授权的全部功能", mode == "home_control", !busy) { mode = "home_control" }
        if (me.isAdmin && me.canSettings && me.canUseHomeControl)
            ListenOption("成员播放权限", "选择每个成员能使用的模式", enabled = !busy, action = onOpenMembers)
        if (error.isNotBlank()) Text(error, color = LocalPalette.current.bad, fontSize = DesignTokens.TypeSize.caption)
        Row(Modifier.fillMaxWidth().padding(DesignTokens.Layout.spaceXlDp),
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp, Alignment.End)) {
            SubActionPill("取消", enabled = !busy, onClick = onDismiss)
            SubActionPill(if (busy) "正在保存…" else "保存", accent = true,
                modifier = Modifier.spec("listen.mode.save", DesignTokens.Layout.chipRadiusDp),
                enabled = !busy && mode != me.experienceMode) {
                scope.launch {
                    app.setExperience(mode).onSuccess { onSaved() }.onFailure { error = it.message ?: "保存失败" }
                }
            }
        }
    }
}

@Composable
internal fun PlaybackMembersSheetContent(app: TrackFerryApp, locked: (Boolean) -> Unit) {
    val account = remember { app.serverConfig.value }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var policy by remember { mutableStateOf("local_only") }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var login by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    fun edit(person: JSONObject?) {
        editing = person
        policy = person?.optString("experience_policy", "local_only") ?: "local_only"
        login = ""
        name = ""
        password = ""
        confirm = false
        notice = ""
    }
    suspend fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        fun authorized() = app.serverConfig.value.deviceToken == account.deviceToken &&
            app.currentMe.value.let { it.isAdmin && it.canSettings && it.canUseHomeControl }
        check(authorized()) { "账号已变化，请重新打开" }
        val result = AdminApiHelper.requestJson(app, method, path, body, experience = true).getOrThrow()
        check(authorized()) { "账号已变化，请重新打开" }
        return result
    }
    fun load(save: JSONObject? = null) {
        if (busy) return
        busy = true
        locked(true)
        scope.launch {
            try {
                notice = ""
                if (save != null) {
                    val id = save.optLong("id")
                    val body = JSONObject().put("experience_policy", policy)
                    val result = if (id == 0L) {
                        require(login.isNotBlank() && login.none(Char::isWhitespace) && password.length >= 8) { "请检查用户名和密码长度" }
                        request("POST", "/api/users", body.put("username", login).put("display_name", name.trim()).put("password", password))
                    } else request("PATCH", "/api/users/$id", body)
                    check(result.getString("experience_policy") == policy) { "暂时无法确认播放权限" }
                    val message = if (id == 0L) "成员已添加" else if (policy == "local_only") "已设为仅纯听模式"
                        else "已允许自由切换，各设备仍保持纯听模式"
                    edit(null)
                    notice = message
                }
                val users = request("GET", "/api/users").getJSONArray("users")
                rows = List(users.length()) { users.getJSONObject(it) }.also { people ->
                    check(people.all { it.optString("experience_policy") in setOf("switchable", "local_only") }) { "请先更新服务端" }
                }
            } catch (error: Exception) {
                notice = error.message ?: "暂时无法读取成员"
            } finally {
                busy = false
                locked(false)
            }
        }
    }
    LaunchedEffect(Unit) { load() }
    BackHandler(editing != null || busy) { if (!busy) { if (confirm) confirm = false else edit(null) } }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
        if (notice.isNotEmpty()) Text(notice, color = LocalPalette.current.ink, fontSize = DesignTokens.TypeSize.body)
        val user = editing
        if (user == null) {
            rows.forEach { person ->
                val admin = person.optString("role") == "admin"
                ListenOption(person.optString("display_name").ifBlank { person.optString("username") } +
                    if (person.optBoolean("disabled")) " · 已停用" else "",
                    if (admin) "管理员 · 允许自由切换" else if (person.optString("experience_policy") == "local_only") "仅纯听模式" else "允许自由切换",
                    enabled = !busy && !admin) { edit(person) }
            }
            if (rows.isEmpty()) SubActionPill(if (busy) "正在读取成员…" else "重试", enabled = !busy) { load() }
            else SubActionPill("添加成员", accent = true, enabled = !busy) { edit(JSONObject()) }
        } else {
            if (!user.has("id")) {
                SubAddressField("用户名", login) { login = it.take(20) }
                SubAddressField("显示名", name) { name = it.take(20) }
                SubPasswordField("初始密码（至少 8 位）", password) { password = it }
            } else Text(user.optString("display_name"), color = LocalPalette.current.ink, fontSize = DesignTokens.TypeSize.body)
            ListenOption("仅纯听模式", "只能在各自登录的手机、电脑或网页上听歌", policy == "local_only", !busy) {
                policy = "local_only"
                confirm = false
            }
            ListenOption("允许自由切换", "每台设备可以单独选择使用模式", policy == "switchable", !busy) {
                policy = "switchable"
                confirm = false
            }
            if (confirm) Text("该成员所有已登录设备将切换到纯听模式，家里正在播放的音乐会继续。",
                color = LocalPalette.current.ink2, fontSize = DesignTokens.TypeSize.body)
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
                SubActionPill("取消", enabled = !busy) { if (confirm) confirm = false else edit(null) }
                SubActionPill(if (busy) "正在保存…" else if (confirm) "确认" else "保存", accent = true,
                    enabled = !busy && policy != user.optString("experience_policy")) {
                    if (!confirm && user.has("id") && policy == "local_only") confirm = true else load(user)
                }
            }
        }
    }
}

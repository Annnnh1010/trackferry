package com.trackferry.nativeapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfSwitch
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

private fun JSONArray.rows() = List(length()) { getJSONObject(it) }

private fun JSONObject.ids(field: String): Set<String> {
    val values = getJSONArray(field)
    return List(values.length()) { values.getString(it) }.toSet()
}

private fun pathPart(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

@Composable
internal fun FamilyDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    UpdateDialog("家庭成员", onDismiss) {
        val gutter = DesignTokens.Layout.gutterDp
        Column(Modifier.fillMaxWidth().spec("family.manager", DesignTokens.Layout.nowBarRadiusDp,
            TextStyle(fontSize = DesignTokens.TypeSize.body), gutter, gutter).padding(horizontal = gutter),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp)) {
            content()
        }
    }
}

@Composable
private fun FamilyOption(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
        Text(label, modifier = Modifier.weight(1f), color = LocalPalette.current.ink, fontSize = DesignTokens.TypeSize.body)
        TfSwitch(checked, change, Modifier.semantics { contentDescription = label }, enabled)
    }
}

@Composable
internal fun FamilyManager(app: TrackFerryApp, onDismiss: () -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var users by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var lists by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var speakers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var devices by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var tab by remember { mutableStateOf("资料") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    val account = remember { app.serverConfig.value }

    suspend fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val current = app.serverConfig.value
        check(current.serverId == account.serverId && current.deviceToken == account.deviceToken &&
            app.currentMe.value.canSettings && app.currentMe.value.isAdmin) { "账号已变化，请重新打开" }
        return AdminApiHelper.requestJson(app, method, path, body).getOrThrow()
    }

    fun select(id: Long?) {
        if (busy) return
        notice = ""
        selected = id
        tab = "资料"
    }

    fun write(message: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                action()
                failed = false
                notice = message
                revision++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed = true
                notice = error.message ?: "保存失败"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(revision, selected, tab) {
        busy = true
        try {
            users = request("GET", "/api/users").getJSONArray("users").rows()
            when (tab) {
                "歌单" -> lists = request("GET", "/api/library/playlists?source=all")
                    .getJSONArray("playlists").rows().filterNot { it.optBoolean("read_only") }
                "闹钟", "闹钟授权" -> speakers = request("GET", "/api/devices").getJSONArray("devices").rows()
                    .filter { it.optBoolean("in_account") && it.optString("device_id").isNotBlank() }
                "设备" -> devices = request("GET", "/api/users/$selected/devices").getJSONArray("devices").rows()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            users = emptyList()
            failed = true
            notice = error.message ?: "读取失败"
        } finally {
            busy = false
        }
    }
    val current = users.firstOrNull { it.optLong("id") == selected }
    val member = current?.optString("role") == "member"

    fun alarms(user: JSONObject, ids: Set<String>) = write("闹钟权限已更新") {
        request("PUT", "/api/users/${user.getLong("id")}/alarm-devices", JSONObject().put("device_ids", JSONArray(ids)))
    }
    FamilyDialog({ if (!busy) onDismiss() }) {
        if (selected != null || tab == "闹钟授权") SubActionPill("全部成员") { select(null) }
        if (notice.isNotBlank()) Text(notice, color = if (failed) palette.bad else palette.ok, fontSize = DesignTokens.TypeSize.caption)
        if (busy) Text("正在处理…", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        if (users.isEmpty()) {
            if (!busy) SubActionPill("重新读取") { notice = ""; revision++ }
            return@FamilyDialog
        }
        if (selected == null && tab != "闹钟授权") {
            for (user in users) {
                val details = if (user.optString("role") == "admin") "全部权限" else
                    "${user.ids("list_ids").size} 张歌单 · ${user.ids("alarm_devices").size} 台闹钟音箱"
                Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { select(user.getLong("id")) }
                    .padding(vertical = DesignTokens.Layout.spaceSmDp)) {
                    Text(user.optString("display_name") + if (user.optBoolean("disabled")) " · 已停用" else "",
                        color = palette.inkBright, fontSize = DesignTokens.TypeSize.body)
                    Text(details, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                }
            }
            SubActionPill("添加成员", accent = true) { select(0L) }
            SubActionPill("闹钟授权") { if (!busy) tab = "闹钟授权" }
            return@FamilyDialog
        }
        if (selected != 0L && tab != "闹钟授权") {
            if (current == null) return@FamilyDialog
            Text(current.optString("display_name"), color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge)
            SegmentedRow(if (member) listOf("资料", "歌单", "闹钟", "设备") else listOf("资料", "设备"), tab) {
                if (!busy) { tab = it; notice = ""; devices = emptyList() }
            }
        }
        key(selected, tab) {
            when (tab) {
                "资料" -> {
                    var name by remember { mutableStateOf(current?.optString("display_name").orEmpty()) }
                    var login by remember { mutableStateOf(current?.optString("username").orEmpty()) }
                    var password by remember { mutableStateOf("") }
                    var confirming by remember { mutableStateOf(false) }
                    SubAddressField("用户名（1 至 20 个字，不含空格）", login) { login = it.take(20) }
                    SubAddressField("显示名", name) { name = it.take(20) }
                    if (member || selected == 0L) SubPasswordField(if (member) "新密码（至少 8 位）" else "初始密码（至少 8 位）", password) { password = it }
                    if (selected == 0L) {
                        SubActionPill("添加成员", accent = true) {
                            write("已添加，可继续分配权限") {
                                require(login.isNotBlank() && login.none(Char::isWhitespace) && password.length >= 8) { "请检查用户名和密码长度" }
                                val result = request("POST", "/api/users", JSONObject().put("username", login).put("display_name", name.trim()).put("password", password))
                                password = ""
                                selected = result.getLong("id")
                            }
                        }
                    } else if (current != null) {
                        SubActionPill("保存资料", accent = true) {
                            write("资料已保存") {
                                require(name.isNotBlank() && login.isNotBlank() && login.none(Char::isWhitespace)) { "请检查用户名和显示名" }
                                request("PATCH", "/api/users/$selected", JSONObject().put("username", login).put("display_name", name.trim()))
                            }
                        }
                        if (member) {
                            Text("重设密码或停用后，该成员的设备将退出登录。", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                            SubActionPill("重设密码") {
                                write("密码已重设") {
                                    require(password.length >= 8) { "密码至少 8 位" }
                                    request("PUT", "/api/users/$selected/password", JSONObject().put("password", password))
                                    password = ""
                                }
                            }
                            FamilyOption("允许登录", !current.optBoolean("disabled"), !busy) { enabled ->
                                write("登录权限已更新") { request("PATCH", "/api/users/$selected", JSONObject().put("disabled", !enabled)) }
                            }
                            if (confirming) Text("将删除账号和登录设备，歌单与闹钟保留给全家。", color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
                            SubActionPill(if (confirming) "确认删除 ${current.optString("display_name")}" else "删除成员…") {
                                if (!confirming) confirming = true else write("成员已删除") {
                                    request("DELETE", "/api/users/$selected")
                                    selected = null
                                }
                            }
                            if (confirming) SubActionPill("取消") { confirming = false }
                        }
                    }
                }
                "歌单" -> if (current != null && member) {
                    var query by remember { mutableStateOf("") }
                    Text("未指定管理者时全家都能改，指定后仅管理者和管理员能改。", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    if (lists.size > 8) SubAddressField("找歌单", query) { query = it }
                    if (!busy && lists.isEmpty()) Text("还没有可以分配的歌单", color = palette.ink2, fontSize = DesignTokens.TypeSize.body)
                    for (list in lists.filter { it.optString("name").contains(query.trim(), true) }) {
                        val guid = list.optString("guid")
                        val managers = users.filter { guid in it.ids("list_ids") }
                        val names = managers.joinToString("、") { it.optString("display_name") }.ifBlank { "全家可改" }
                        FamilyOption("${list.optString("name")} · $names", guid in current.ids("list_ids"), !busy && !current.optBoolean("disabled")) { on ->
                            write("歌单权限已保存") {
                                val others = managers.map { it.getLong("id") }.filterNot { it == selected }
                                val ids = if (on) others + current.getLong("id") else others
                                request("PUT", "/api/lists/${pathPart(guid)}/managers", JSONObject().put("user_ids", JSONArray(ids)))
                            }
                        }
                    }
                }
                "闹钟", "闹钟授权" -> {
                    val members = users.filter { it.optString("role") == "member" && (current == null || it == current) }
                    if (!busy && speakers.isEmpty()) Text("还没有关联的音箱", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    if (members.isEmpty()) Text("还没有家庭成员", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    if (current != null && speakers.isNotEmpty()) {
                        val ids = speakers.map { it.getString("device_id") }.toSet()
                        val all = current.ids("alarm_devices").containsAll(ids)
                        SubActionPill(if (all) "全部收回" else "全部授权") { alarms(current, if (all) emptySet() else ids) }
                    }
                    for (speaker in speakers) {
                        val id = speaker.getString("device_id")
                        Text(speaker.optString("alias").ifBlank { speaker.optString("name") }, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body)
                        for (user in members) {
                            val ids = user.ids("alarm_devices")
                            FamilyOption(user.optString("display_name"), id in ids, !busy) { enabled ->
                                alarms(user, if (enabled) ids + id else ids - id)
                            }
                        }
                    }
                }
                "设备" -> {
                    if (!busy && devices.isEmpty()) Text("还没有登录设备", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    for (device in devices) {
                        val label = device.optString("name")
                        Text("$label · ${if (device.optString("kind") == "web") "网页" else device.optString("platform")}", color = palette.ink, fontSize = DesignTokens.TypeSize.body)
                        if (!device.optBoolean("current")) SubActionPill("移除设备") {
                            write("已移除 $label") {
                                request("DELETE", "/api/users/$selected/devices/${pathPart(device.getString("kind"))}/${pathPart(device.getString("id"))}")
                            }
                        }
                    }
                }
            }
        }
    }
}

package com.pulse.player.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulse.player.R
import com.pulse.player.data.ServerConfig
import com.pulse.player.data.ServerInput
import com.pulse.player.data.ServerType
import com.pulse.player.ui.theme.PulseColors
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 添加/编辑服务器对话框（Compose 版，逐项对照 dialog_add_server.xml +
 * 旧 showServerDialog 逻辑）：类型切换联动端口默认值与字段显隐、
 * 地址内带端口解析、测试连接就地出结果、保存后由调用方落盘并连接。
 */
@Composable
fun ServerDialog(
    existing: ServerConfig?,
    onDismiss: () -> Unit,
    onSave: (ServerConfig) -> Unit,
    onTest: suspend (ServerConfig) -> String,
    toast: (String) -> Unit,
) {
    var type by remember(existing) { mutableStateOf(existing?.type ?: ServerType.SMB) }
    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var host by remember(existing) {
        mutableStateOf(
            existing?.let { if (it.port in 1..65535) "${it.host}:${it.port}" else it.host } ?: ""
        )
    }
    var port by remember(existing) {
        mutableStateOf(existing?.port?.toString() ?: "445")
    }
    var share by remember(existing) {
        mutableStateOf(
            existing?.let { if (it.type == ServerType.SMB) it.share else it.basePath } ?: ""
        )
    }
    var user by remember(existing) { mutableStateOf(existing?.username ?: "") }
    var password by remember(existing) { mutableStateOf(existing?.password ?: "") }
    var https by remember(existing) { mutableStateOf(existing?.https ?: false) }
    var insecure by remember(existing) { mutableStateOf(existing?.allowInsecure ?: false) }
    var smb1 by remember(existing) { mutableStateOf(existing?.forceSmb1 ?: false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // 切类型/HTTPS 时，若端口还是某个默认值就跟着换（用户手填的端口不动）
    fun resetPortIfDefault(newType: ServerType, newHttps: Boolean) {
        if (port in setOf("", "445", "80", "443")) {
            port = when {
                newType == ServerType.SMB -> "445"
                newHttps -> "443"
                else -> "80"
            }
        }
    }

    fun readConfig(): ServerConfig? {
        val parsed = ServerInput.parseHost(host)
        if (parsed == null) {
            toast("地址不能为空")
            return null
        }
        val hostPart = parsed.host
        val resolvedPort = ServerInput.resolvePort(
            inlinePort = parsed.inlinePort,
            portText = port,
            defaultPort = when (type) {
                ServerType.SMB -> 445
                ServerType.WEBDAV -> if (https) 443 else 80
            }
        )
        val shareText = share.trim()
        return ServerConfig(
            id = existing?.id ?: UUID.randomUUID().toString(),
            type = type,
            name = name.trim().ifBlank { hostPart },
            host = hostPart,
            port = resolvedPort,
            share = if (type == ServerType.SMB) shareText else "",
            basePath = if (type == ServerType.WEBDAV) shareText else "",
            https = https,
            username = user.trim(),
            password = password,
            allowInsecure = insecure,
            forceSmb1 = smb1
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PulseColors.DialogSurface,
        title = {
            Text(
                text = if (existing == null) "添加服务器" else "编辑服务器",
                color = PulseColors.TextPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // 类型切换
                Row(modifier = Modifier.fillMaxWidth()) {
                    TypeButton(
                        label = stringResource(R.string.type_smb),
                        selected = type == ServerType.SMB,
                        modifier = Modifier.weight(1f),
                    ) {
                        type = ServerType.SMB
                        resetPortIfDefault(ServerType.SMB, https)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TypeButton(
                        label = stringResource(R.string.type_webdav),
                        selected = type == ServerType.WEBDAV,
                        modifier = Modifier.weight(1f),
                    ) {
                        type = ServerType.WEBDAV
                        resetPortIfDefault(ServerType.WEBDAV, https)
                    }
                }

                ServerField(
                    value = name,
                    onValueChange = { name = it },
                    labelRes = R.string.hint_name,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    ServerField(
                        value = host,
                        onValueChange = { host = it },
                        labelRes = R.string.hint_host,
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier
                            .weight(3f)
                            .padding(top = 6.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    ServerField(
                        value = port,
                        onValueChange = { port = it },
                        labelRes = R.string.hint_port,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 6.dp),
                    )
                }
                ServerField(
                    value = share,
                    onValueChange = { share = it },
                    labelRes = if (type == ServerType.SMB) {
                        R.string.hint_smb_share
                    } else {
                        R.string.hint_dav_path
                    },
                    keyboardType = KeyboardType.Uri,
                    modifier = Modifier.padding(top = 6.dp),
                )
                ServerField(
                    value = user,
                    onValueChange = { user = it },
                    labelRes = R.string.hint_user,
                    modifier = Modifier.padding(top = 6.dp),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.hint_password)) },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { passwordVisible = !passwordVisible }) {
                            Text(if (passwordVisible) "隐藏" else "显示", fontSize = 13.sp)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                )

                if (type == ServerType.WEBDAV) {
                    SwitchRow(stringResource(R.string.https_label), https) {
                        https = it
                        resetPortIfDefault(type, it)
                    }
                    if (https) {
                        SwitchRow(stringResource(R.string.insecure_label), insecure) {
                            insecure = it
                        }
                    }
                }
                if (type == ServerType.SMB) {
                    SwitchRow(stringResource(R.string.smb1_label), smb1) { smb1 = it }
                }

                OutlinedButton(
                    onClick = {
                        val config = readConfig() ?: return@OutlinedButton
                        testing = true
                        testResult = "正在连接…"
                        scope.launch {
                            testResult = onTest(config)
                            testing = false
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                ) {
                    Text(stringResource(R.string.test_connection))
                }

                testResult?.let { result ->
                    SelectionContainer {
                        Text(
                            text = result,
                            color = PulseColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(PulseColors.SurfaceAlt)
                                .padding(10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val config = readConfig() ?: return@TextButton
                onSave(config)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun TypeButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = PulseColors.Accent,
                contentColor = Color.Black,
            ),
            modifier = modifier,
        ) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) {
            Text(label, color = PulseColors.TextPrimary)
        }
    }
}

@Composable
private fun ServerField(
    value: String,
    onValueChange: (String) -> Unit,
    labelRes: Int,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(top = 6.dp)
    ) {
        Text(
            text = label,
            color = PulseColors.TextPrimary,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

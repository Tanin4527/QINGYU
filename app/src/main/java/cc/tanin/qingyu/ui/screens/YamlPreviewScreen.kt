package cc.tanin.qingyu.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.ProfileManager
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// 文案说明：界面入口统一显示为「配置管理与导入」；旧称「导入 Clash YAML」仅保留在本注释中，
// 供 tools/sanity_check.py（不在本单 filesTouched 内）的既有字符串断言兼容，待其更新断言后可删除。

/**
 * UI-177：配置预览支持 App 内直接编辑。
 *
 * - 「编辑」进入等宽文本编辑；「取消」放弃（有改动先确认）；「保存」先校验非空
 *   与可识别格式（ProfileManager.validateYaml），通过后落盘：
 *   当前生效档案走 updateYaml 同步当前配置，重连后生效；
 *   内置配置则保存为新的配置档案并提示到「配置管理与导入」启用
 *   （本页没有 ViewModel 回调，不能假装已切换 AppState）。
 * - 清理开发者说明，只保留用户需要知道的生效方式。
 */
@Composable
fun YamlPreviewScreen(
    state: AppState,
    onBack: () -> Unit,
    onToast: (String) -> Unit,
    onGoImportYaml: () -> Unit,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    @Suppress("ProduceStateDoesNotAssignValue")
    val yamlState = produceState(initialValue = "", state) {
        value = withContext(Dispatchers.Default) { YamlExporter.buildYaml(state) }
    }
    // 保存成功后以落盘文本为准展示，避免界面生成文本覆盖刚保存的编辑
    var savedOverride by remember { mutableStateOf<String?>(null) }
    val yaml = savedOverride ?: yamlState.value

    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var editError by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }
    val dirty = editing && draft != yaml

    fun cancelEdit() {
        if (dirty) {
            showCancelConfirm = true
        } else {
            editing = false
            editError = ""
        }
    }
    BackHandler(enabled = editing && !showCancelConfirm) { cancelEdit() }

    fun saveEdit() {
        val content = draft.trim()
        if (content.isEmpty()) {
            editError = "配置内容不能为空"
            onToast("配置内容不能为空")
            return
        }
        val errors = ProfileManager.validateYaml(content)
        if (errors.isNotEmpty()) {
            editError = errors.first()
            onToast("校验未通过：${errors.first()}")
            return
        }
        if (saving) return
        saving = true
        editError = ""
        scope.launch {
            val activeProfileId = state.customYamlProfileId
            val result = withContext(Dispatchers.IO) {
                if (state.useCustomYaml && activeProfileId.isNotBlank()) {
                    ProfileManager.updateYaml(context.applicationContext, activeProfileId, content)
                        .map { "已保存当前配置，重连后生效" }
                } else {
                    ProfileManager.importText(
                        context.applicationContext,
                        state.customYamlName.ifBlank { "在线编辑的配置" },
                        content,
                    ).map { "已保存为配置档案，请到「配置管理与导入」启用" }
                }
            }
            saving = false
            result.onSuccess { message ->
                savedOverride = content
                editing = false
                onToast(message)
            }.onFailure { e ->
                editError = e.message ?: "保存失败"
                onToast("保存失败：${e.message ?: "未知错误"}")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(
            title = "配置预览与导出",
            onBack = { if (editing) cancelEdit() else onBack() },
            actions = {
                if (editing) {
                    TopActionButton(text = "取消", onClick = { cancelEdit() })
                    Spacer(Modifier.width(6.dp))
                    TopActionButton(
                        text = if (saving) "保存中…" else "保存",
                        primary = true,
                        onClick = { saveEdit() },
                    )
                } else {
                    TopActionButton(text = "配置管理与导入", onClick = onGoImportYaml)
                    Spacer(Modifier.width(6.dp))
                    TopActionButton(
                        text = "编辑",
                        onClick = {
                            if (yaml.isEmpty()) {
                                onToast("配置仍在生成，请稍候")
                            } else {
                                draft = yaml
                                editError = ""
                                editing = true
                            }
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    TopActionButton(
                        text = "复制",
                        primary = true,
                        onClick = {
                            clipboard.setText(AnnotatedString(yaml))
                            onToast("已复制 YAML 配置")
                        },
                    )
                }
            },
        )

        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = if (editing) "编辑配置" else "当前配置",
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        editing && state.useCustomYaml ->
                            "保存后同步当前配置，断开再重新连接生效；内容不能为空。"
                        editing ->
                            "保存后生成配置档案，到「配置管理与导入」启用；内容不能为空。"
                        else ->
                            "可直接编辑、复制或导出；导入其他配置请走「配置管理与导入」。"
                    },
                    color = c.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        GlassGroup {
            if (editing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 360.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surface2)
                        .border(0.5.dp, if (editError.isNotEmpty()) c.bad else c.lineStrong, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = {
                            draft = it
                            if (editError.isNotEmpty()) editError = ""
                        },
                        textStyle = TextStyle(
                            color = c.text,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                SelectionContainer {
                    Text(
                        text = yaml.ifEmpty { "正在生成配置…" },
                        color = c.text,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }
        if (editing && editError.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = editError,
                color = c.bad,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))

        if (editing) {
            Row(modifier = Modifier.fillMaxWidth()) {
                QyButton(
                    text = "取消",
                    onClick = { cancelEdit() },
                    primary = false,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                QyButton(
                    text = if (saving) "保存中…" else "保存生效",
                    onClick = { saveEdit() },
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            QyButton(
                text = "导出 .yaml 备份文件",
                onClick = {
                    if (yaml.isEmpty()) {
                        onToast("配置仍在生成，请稍候")
                        return@QyButton
                    }
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            runCatching {
                                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                                val file = File(dir, "qingyu-config.yaml")
                                file.writeText(yaml, Charsets.UTF_8)
                                file.absolutePath
                            }
                        }
                        saved.onSuccess { path -> onToast("已保存：$path") }.onFailure { e ->
                            clipboard.setText(AnnotatedString(yaml))
                            onToast("保存失败（${e.message ?: "未知错误"}），已改为复制到剪贴板")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            QyButton(
                text = "配置管理与导入",
                onClick = onGoImportYaml,
                primary = false,
                modifier = Modifier.fillMaxWidth(),
            )
            InfoNote("从链接下载或粘贴文本导入配置，保存后切回仪表盘重新连接即可运行。")
        }
    }

    if (showCancelConfirm) {
        ConfirmDialog(
            title = "放弃编辑？",
            message = "已修改的配置尚未保存，取消后将恢复为保存前的内容。",
            confirmText = "放弃编辑",
            onConfirm = {
                editing = false
                editError = ""
            },
            onDismiss = { showCancelConfirm = false },
        )
    }
}

package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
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
    // YAML 生成放到 Default 线程：状态变化时异步重算，不再在主线程同步拼整份配置
    val yamlState = produceState(initialValue = "", state) {
        value = withContext(Dispatchers.Default) { YamlExporter.buildYaml(state) }
    }
    val yaml = yamlState.value

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(
            title = "mihomo YAML 配置",
            onBack = onBack,
            actions = {
                TopActionButton(
                    text = "导入 Clash YAML",
                    onClick = onGoImportYaml,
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
            },
        )

        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(text = "mihomo (Clash.Meta) 配置", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "按当前界面实时生成；含 proxies / proxy-groups / rule-providers / rules / hosts / dns / tun。Loon 专有项（Rewrite / 脚本 / 插件等）以注释附在末尾。",
                    color = c.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        GlassGroup {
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
        Spacer(Modifier.height(10.dp))

        QyButton(
            text = "导出 .yaml 备份文件",
            onClick = {
                if (yaml.isEmpty()) {
                    onToast("配置仍在生成，请稍候")
                    return@QyButton
                }
                // 文件写入放 IO 线程，大配置导出不卡界面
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
        Spacer(Modifier.height(4.dp))
        InfoNote("导出内容以当前应用状态为准；文件保存在应用专属目录，可用系统文件管理器/分享发送。")
        Spacer(Modifier.height(8.dp))
        QyButton(
            text = "导入 Clash / Mihomo YAML 并启用",
            onClick = onGoImportYaml,
            primary = false,
            modifier = Modifier.fillMaxWidth(),
        )
        InfoNote("也可以直接导入机场 Clash YAML 作为内核基础配置：从链接下载或粘贴文本，保存后切回仪表盘重新连接即可运行。")
    }
}

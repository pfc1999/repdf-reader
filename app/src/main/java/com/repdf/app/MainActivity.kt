package com.repdf.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.repdf.app.ui.HomeScreen
import com.repdf.app.ui.ReaderRoute
import com.repdf.app.ui.RepdfTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RepdfTheme {
                RepdfApp()
            }
        }
    }
}

sealed interface AppScreen {
    data object Home : AppScreen
    data class Reader(val path: String, val title: String) : AppScreen
}

@Composable
fun RepdfApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf<AppScreen>(AppScreen.Home) }
    var busy by remember { mutableStateOf(false) }
    var homeError by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = screen is AppScreen.Reader) {
        screen = AppScreen.Home
    }

    when (val current = screen) {
        AppScreen.Home -> HomeScreen(
            busy = busy,
            error = homeError,
            onOpenUri = { uri ->
                if (!busy) {
                    scope.launch {
                        busy = true
                        homeError = null
                        try {
                            val copied = PdfFiles.copyUriToCache(context, uri)
                            screen = AppScreen.Reader(copied.path, copied.displayName)
                        } catch (t: Throwable) {
                            homeError = t.message ?: "打开文件失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            onOpenSample = { key ->
                if (!busy) {
                    scope.launch {
                        busy = true
                        homeError = null
                        try {
                            val (asset, title, fileName) = when (key) {
                                "scan" -> Triple(
                                    "samples/low_quality_scan.pdf",
                                    "低质扫描件",
                                    "sample_low_quality_scan.pdf",
                                )
                                else -> Triple(
                                    "samples/tables_formulas.pdf",
                                    "带表格公式",
                                    "sample_tables_formulas.pdf",
                                )
                            }
                            val copied = PdfFiles.copyAssetToCache(context, asset, title, fileName)
                            screen = AppScreen.Reader(copied.path, copied.displayName)
                        } catch (t: Throwable) {
                            homeError = t.message ?: "加载示例失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )

        is AppScreen.Reader -> ReaderRoute(
            path = current.path,
            title = current.title,
            onBack = { screen = AppScreen.Home },
        )
    }
}

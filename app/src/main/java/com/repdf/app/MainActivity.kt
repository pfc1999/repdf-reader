package com.repdf.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.repdf.app.cache.CachedDocumentSummary
import com.repdf.app.cache.DocumentCache
import com.repdf.app.ui.CacheListScreen
import com.repdf.app.ui.EInkPreferences
import com.repdf.app.ui.LocalEInkMode
import com.repdf.app.ui.HomeScreen
import com.repdf.app.ui.LegalNoticesScreen
import com.repdf.app.ui.ReaderRoute
import com.repdf.app.ui.RepdfTheme
import com.repdf.core.PagePreprocessSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RepdfApp()
        }
    }
}

sealed interface AppScreen {
    data object Home : AppScreen
    data object CacheList : AppScreen
    data object Notices : AppScreen
    data class Reader(
        val path: String,
        val title: String,
        val cachedEntryId: String? = null,
        val reprocessEntryId: String? = null,
        val initialPreprocess: PagePreprocessSettings? = null,
        val sessionNonce: Long = 0L,
    ) : AppScreen
}

@Composable
fun RepdfApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf<AppScreen>(AppScreen.Home) }
    var busy by remember { mutableStateOf(false) }
    var homeError by remember { mutableStateOf<String?>(null) }
    var cachedEntries by remember { mutableStateOf<List<CachedDocumentSummary>>(emptyList()) }
    var cacheBusyId by remember { mutableStateOf<String?>(null) }
    var cacheRefresh by remember { mutableStateOf(0) }
    var sessionSerial by remember { mutableStateOf(0L) }
    var eInkEnabled by remember { mutableStateOf(EInkPreferences.isEnabled(context)) }

    LaunchedEffect(screen, cacheRefresh) {
        if (screen !is AppScreen.Reader) {
            cachedEntries = withContext(Dispatchers.IO) { DocumentCache.list(context) }
        }
    }

    BackHandler(enabled = screen !is AppScreen.Home) {
        screen = AppScreen.Home
        cacheRefresh++
    }

    fun openFresh(path: String, title: String, preprocess: PagePreprocessSettings? = null) {
        sessionSerial++
        screen = AppScreen.Reader(
            path = path,
            title = title,
            initialPreprocess = preprocess,
            sessionNonce = sessionSerial,
        )
    }

    CompositionLocalProvider(LocalEInkMode provides eInkEnabled) {
        RepdfTheme(eInkMode = eInkEnabled) {
            when (val current = screen) {
        AppScreen.Home -> HomeScreen(
            busy = busy,
            error = homeError,
            cachedCount = cachedEntries.size,
            eInkEnabled = eInkEnabled,
            onEInkEnabledChange = { enabled ->
                eInkEnabled = enabled
                EInkPreferences.setEnabled(context, enabled)
            },
            onOpenCacheList = { screen = AppScreen.CacheList },
            onOpenNotices = { screen = AppScreen.Notices },
            onOpenUri = { uri ->
                if (!busy) {
                    scope.launch {
                        busy = true
                        homeError = null
                        try {
                            val copied = PdfFiles.copyUriToCache(context, uri)
                            openFresh(copied.path, copied.displayName)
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
                            openFresh(copied.path, copied.displayName)
                        } catch (t: Throwable) {
                            homeError = t.message ?: "加载示例失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )

        AppScreen.CacheList -> CacheListScreen(
            entries = cachedEntries,
            busyId = cacheBusyId,
            onBack = {
                screen = AppScreen.Home
                cacheRefresh++
            },
            onOpen = { entry ->
                sessionSerial++
                screen = AppScreen.Reader(
                    path = entry.sourcePath,
                    title = entry.title,
                    cachedEntryId = entry.id,
                    sessionNonce = sessionSerial,
                )
            },
            onReprocess = { entry ->
                if (cacheBusyId == null) {
                    sessionSerial++
                    screen = AppScreen.Reader(
                        path = entry.sourcePath,
                        title = entry.title,
                        reprocessEntryId = entry.id,
                        sessionNonce = sessionSerial,
                    )
                }
            },
            onClear = { entry ->
                if (cacheBusyId == null) {
                    scope.launch {
                        cacheBusyId = entry.id
                        try {
                            withContext(Dispatchers.IO) { DocumentCache.remove(context, entry.id) }
                            cachedEntries = withContext(Dispatchers.IO) { DocumentCache.list(context) }
                        } finally {
                            cacheBusyId = null
                        }
                    }
                }
            },
        )

        AppScreen.Notices -> LegalNoticesScreen(
            onBack = { screen = AppScreen.Home },
        )

        is AppScreen.Reader -> ReaderRoute(
            path = current.path,
            title = current.title,
            cachedEntryId = current.cachedEntryId,
            reprocessEntryId = current.reprocessEntryId,
            initialPreprocess = current.initialPreprocess,
            sessionKey = "${current.path}|${current.cachedEntryId.orEmpty()}|${current.reprocessEntryId.orEmpty()}|${current.sessionNonce}",
            onBack = {
                screen = AppScreen.Home
                cacheRefresh++
            },
        )
            }
        }
    }
}

package com.repdf.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp

/** Direct page-number jump shared by the reflowed output and the debug overlay. */
@Composable
fun PageJumpDialog(
    totalPages: Int,
    initialPage: Int,
    readyPages: Int = totalPages,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit,
) {
    val total = totalPages.coerceAtLeast(1)
    val ready = readyPages.coerceIn(0, total)
    var text by remember(total, initialPage) { mutableStateOf(initialPage.coerceIn(1, total).toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    fun submit() {
        val page = text.toIntOrNull()
        if (page == null || page !in 1..total) {
            error = "请输入 1 到 $total 之间的页码"
        } else if (page > ready) {
            error = "第 $page 页仍在解析，当前可跳到第 $ready 页"
        } else {
            error = null
            onJump(page)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转页码", fontSize = 18.sp) },
        text = {
            Column {
                Text(
                    if (ready < total) "共 $total 页，当前已就绪 $ready 页；可先跳到已解析页面。"
                    else "共 $total 页，输入目标页码后直接跳转。",
                    fontSize = 13.sp,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        if (value.length <= 5 && value.all { it.isDigit() }) {
                            text = value
                            error = null
                        }
                    },
                    label = { Text("页码") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = { error?.let { Text(it, fontSize = 11.sp) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }) { Text("跳转") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

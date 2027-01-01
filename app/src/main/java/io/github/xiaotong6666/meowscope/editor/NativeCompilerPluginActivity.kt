/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package io.github.xiaotong6666.meowscope.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import top.yukonga.miuix.kmp.basic.BasicComponent
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NativeCompilerPluginActivity : ComponentActivity() {
    private var status by mutableStateOf("")
    private var message by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var job: Job? = null
    private var pending: File? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importApk(uri)
    }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (packageManager.canRequestPackageInstalls()) {
            installPending()
        } else {
            message = getString(R.string.compiler_plugin_permission)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pending = savedInstanceState?.getString("pending")?.let { name ->
            File(cacheDir, "compiler-plugin/$name").takeIf { name.matches(Regex("plugin-[a-zA-Z0-9-]+\\.apk")) && it.isFile }
        }
        setScopeContent {
            ScopePage(stringResource(R.string.compiler_plugin), onBack = { finish() }) {
                Group(stringResource(R.string.plugin_status)) {
                    BasicComponent(title = status, summary = stringResource(R.string.compiler_plugin_summary, Build.SUPPORTED_ABIS[0]))
                }
                Group(stringResource(R.string.plugin_install)) {
                    Action(stringResource(R.string.compiler_plugin_download), enabled = !busy) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/XiaoTong6666/MeowScope/releases")))
                        } catch (failure: Exception) {
                            message = failure.message
                        }
                    }
                    Action(stringResource(R.string.compiler_plugin_import), enabled = !busy && Build.VERSION.SDK_INT >= 29) {
                        picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                    }
                    if (busy) Action(stringResource(R.string.cancel)) { job?.cancel() }
                    message?.let { BasicComponent(title = it) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            status = withContext(Dispatchers.IO) {
                try {
                    val plugin = NativeCompilerPlugin.installed(applicationContext)
                    getString(R.string.compiler_plugin_installed, plugin.version)
                } catch (failure: Exception) {
                    failure.message ?: getString(R.string.compiler_plugin_missing)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pending?.let { outState.putString("pending", it.name) }
        super.onSaveInstanceState(outState)
    }

    private fun importApk(uri: Uri) {
        if (busy) return
        busy = true
        message = getString(R.string.compiler_plugin_importing)
        val app = applicationContext
        job = lifecycleScope.launch {
            try {
                pending = withTimeout(120_000) { copyApk(app, uri) }
                installPending()
            } catch (_: TimeoutCancellationException) {
                message = getString(R.string.compiler_plugin_timeout)
            } catch (canceled: CancellationException) {
                message = null
                throw canceled
            } catch (failure: Exception) {
                message = failure.message
            } finally {
                busy = false
            }
        }
    }

    private fun installPending() {
        val apk = pending ?: return
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.compiler-plugin", apk)
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            pending = null
            message = getString(R.string.compiler_plugin_confirm)
        } catch (failure: Exception) {
            message = failure.message
        }
    }
}

private suspend fun copyApk(context: Context, uri: Uri): File = suspendCancellableCoroutine { continuation ->
    val cancellation = DocumentImport.ImportCancellation()
    continuation.invokeOnCancellation { cancellation.cancel() }
    try {
        DocumentImport.execute {
            var output: File? = null
            try {
                val directory = File(context.cacheDir, "compiler-plugin").apply { mkdirs() }
                // Keep an APK already handed to the system installer until the next import.
                directory.listFiles()?.forEach { it.delete() }
                output = File.createTempFile("plugin-", ".apk", directory)
                val asset = context.contentResolver.openAssetFileDescriptor(uri, "r", cancellation.signal)
                    ?: throw IOException(context.getString(R.string.compiler_plugin_invalid))
                DocumentImport.PollingDocumentInputStream.take(asset, cancellation, NativeCompilerPlugin.MAX_APK_BYTES).use { input ->
                    output.outputStream().use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            cancellation.check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > NativeCompilerPlugin.MAX_APK_BYTES) throw IOException(context.getString(R.string.compiler_plugin_size))
                            sink.write(buffer, 0, count)
                        }
                    }
                }
                cancellation.check()
                NativeCompilerPlugin.validateArchive(context, output)
                cancellation.check()
                val completed = output
                continuation.resume(completed) { _, file, _ -> file.delete() }
                output = null
            } catch (failure: Exception) {
                continuation.resumeWithException(failure)
            } finally {
                output?.delete()
                cancellation.done()
            }
        }
    } catch (failure: Exception) {
        continuation.resumeWithException(failure)
    }
}

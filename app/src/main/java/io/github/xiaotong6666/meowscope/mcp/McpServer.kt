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

package io.github.xiaotong6666.meowscope.mcp

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import io.github.xiaotong6666.meowscope.BuildConfig
import io.github.xiaotong6666.meowscope.bundle.BundleSigner
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler
import io.github.xiaotong6666.meowscope.control.ControlState
import io.github.xiaotong6666.meowscope.editor.CompilationManager
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStatelessStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceResult
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException

/** The SDK owns HTTP transport; documents and compiler jobs belong to the controller. */
class McpServer(context: Context, port: Int, token: String, failure: Consumer<Throwable>) {
    private val application = context.applicationContext
    private val library = ScriptLibrary.get(context.applicationContext)
    private val compiler = CompilationManager.get(context.applicationContext)
    private val toolNames = mutableListOf<String>()
    private val admission = Any()
    private var artifactUpload: ArtifactUpload? = null

    private class ArtifactUpload(val id: String, val format: String, val document: String, val revision: String, val name: String, val digest: String, size: Int) {
        val bytes = ByteArray(size)
        var received = 0
        var finishing = false
        val expires = SystemClock.elapsedRealtime() + 300_000
    }
    private val enabled = AtomicBoolean(true)
    private val authorization = "Bearer $token".toByteArray(Charsets.UTF_8)
    private val protocol = protocolServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> failure.accept(error) })
    private val engine = scope.embeddedServer(CIO, host = "0.0.0.0", port = port) {
        intercept(ApplicationCallPipeline.Plugins) {
            val provided = call.request.header(HttpHeaders.Authorization)?.toByteArray(Charsets.UTF_8)
            if (!enabled.get() || provided == null || !MessageDigest.isEqual(authorization, provided)) {
                call.response.headers.append(HttpHeaders.WWWAuthenticate, "Bearer realm=\"meowscope\"")
                call.respond(HttpStatusCode.Unauthorized)
                finish()
            }
        }
        val hosts = mutableSetOf("localhost", "127.0.0.1")
        NetworkInterface.getNetworkInterfaces()?.asSequence()?.forEach { network ->
            network.inetAddresses.asSequence().filterIsInstance<Inet4Address>().forEach { address ->
                if (!address.isAnyLocalAddress) hosts.add(address.hostAddress!!)
            }
        }
        // Keep Host/Origin validation when accepting connections to the phone's network addresses.
        mcpStatelessStreamableHttp(
            allowedHosts = hosts.toList(),
            allowedOrigins = hosts.map { "http://$it:$port" },
        ) { protocol }
    }

    fun start() {
        engine.start(wait = false)
    }

    fun revoke() {
        synchronized(admission) {
            enabled.set(false)
            artifactUpload = null
        }
    }

    fun close() {
        revoke()
        try {
            engine.stop(0, 2_000)
        } finally {
            runBlocking {
                try {
                    withTimeout(2_000) { protocol.close() }
                } finally {
                    scope.cancel()
                    withTimeout(2_000) { scope.coroutineContext.job.join() }
                }
            }
        }
    }

    private fun protocolServer(): Server {
        val server = Server(
            Implementation(name = "meowscope", version = BuildConfig.VERSION_NAME),
            ServerOptions(
                capabilities = ServerCapabilities(
                    tools = ServerCapabilities.Tools(listChanged = false),
                    resources = ServerCapabilities.Resources(subscribe = false, listChanged = false),
                ),
            ),
            instructionsProvider = {
                """
                Prefer the connected MCP tools directly for interactive debugging. Sending source,
                compiling it, deploying it and reading results do not require a host-side Python
                script, HTTP wrapper or ADB command. Check meowscope_status and target_list first.

                For UI or runtime inspection of an application you develop or are authorized to test,
                use a bounded Java/Kotlin diagnostic document in the selected target process.
                document_create and document_save accept source text; compilation_start compiles it
                without executing it. Poll compilation_status and inspect diagnostics before deployment.
                Use the exact registered target instance and preserve the tool's request/session identities.

                A diagnostic script can inspect Android Views. Compose screens may require the
                semantics tree or accessibility node provider; a View tree alone can omit their text
                and controls. Access UI objects on the main thread, keep observations read-only and
                bound traversal and output. Return results through script logs or managed observations,
                then read target_logs or target_events with their cursors and loss indicators.
                Stop the exact diagnostic session after use and confirm cleanup with target_session_status.

                Use target_launch to open the selected app's launcher and target_stop_package to stop it.
                Authorized su enables Android package force-stop (stopped=true); without su, stopping
                falls back to self-exit of captured injected processes. Check backend and stopped in
                the response: this fallback cannot stop uninjected processes or mark the package stopped.
                Without su, launch uses ordinary Android activity startup; LAUNCH_REQUESTED is subject
                to background-start restrictions. Read target_package_status and refresh target_list.
                Do not automatically retry an unconfirmed package operation: inspect current state first.
                There is currently no dedicated UI-tree or click tool.
                target_terminate asks one already injected, registered process instance to exit;
                confirm its death with target_exit_result. It does not stop every process of the package,
                mark the package force-stopped, or launch it again. Scope approval does not inject an
                already running process. Startup publication takes effect on a subsequent app launch.
                For a restart, finish stopping before calling target_launch, then select the new instance.
                Process exit alone is not an app restart. Startup profiles are unchanged by package stop.
                """.trimIndent()
            },
        )
        tool(server, "meowscope_status", "Read the local MeowScope service and supported operations.", ToolSchema()) {
            require(it.isEmpty()) { "This tool accepts no arguments" }
            status()
        }
        tool(
            server,
            "documents_list",
            "List local script documents, ordered by ID. Continue with nextCursor as afterId.",
            ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("afterId") { put("type", "string") }
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", 20)
                    }
                },
            ),
        ) { arguments ->
            require(arguments.keys.all { it in setOf("afterId", "limit") }) { "Unknown argument" }
            documents(string(arguments, "afterId"), integer(arguments, "limit", 20, 1, 20))
        }
        tool(
            server,
            "document_read",
            "Read a bounded page of local source or compiler diagnostics. Offsets count Unicode code points. " +
                "Use the returned revision on subsequent pages; changed documents return an error.",
            ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("id") { put("type", "string") }
                    putJsonObject("field") {
                        put("type", "string")
                        put("enum", JsonArray(listOf(JsonPrimitive("source"), JsonPrimitive("diagnostics"))))
                    }
                    putJsonObject("revision") { put("type", "string") }
                    putJsonObject("offset") {
                        put("type", "integer")
                        put("minimum", 0)
                    }
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", 4096)
                    }
                },
                required = listOf("id"),
            ),
        ) { arguments -> readDocument(arguments) }
        tool(
            server,
            "document_create",
            "Create a local document from its language template. Supply a new UUID as id; retrying the same id and language returns the existing document without resetting it.",
            ToolSchema(
                properties = buildJsonObject {
                    put("id", stringSchema())
                    put(
                        "language",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(ScriptCompiler.Language.values().map { JsonPrimitive(it.name) }))
                        },
                    )
                },
                required = listOf("id", "language"),
            ),
            readOnly = false,
            idempotent = true,
        ) { arguments ->
            require(arguments.keys.all { it in setOf("id", "language") }) { "Unknown argument" }
            metadata(library.create(requiredString(arguments, "id"), ScriptCompiler.Language.valueOf(requiredString(arguments, "language"))))
        }
        tool(
            server,
            "document_save",
            "Save a document's title, entry and source using its latest editRevision. Source is limited to 128 KiB UTF-8. A conflict leaves the saved document unchanged.",
            ToolSchema(
                properties = buildJsonObject {
                    put("id", stringSchema())
                    put("editRevision", stringSchema())
                    put("title", stringSchema(80))
                    put("entry", stringSchema(200))
                    put("source", stringSchema(ScriptCompiler.MAX_SOURCE_BYTES))
                },
                required = listOf("id", "editRevision", "title", "entry", "source"),
            ),
            readOnly = false,
            destructive = true,
            idempotent = true,
        ) { arguments ->
            require(arguments.keys.all { it in setOf("id", "editRevision", "title", "entry", "source") }) { "Unknown argument" }
            metadata(
                library.save(
                    requiredString(arguments, "id"),
                    requiredString(arguments, "title", 80),
                    requiredString(arguments, "entry", 200),
                    requiredString(arguments, "source", ScriptCompiler.MAX_SOURCE_BYTES),
                    requiredString(arguments, "editRevision"),
                ),
            )
        }
        tool(
            server,
            "document_delete",
            "Delete local source, artifacts and attachments after checking editRevision. Cancels this document's compilation and retains deployment records. Does not stop deployed sessions or change startup profiles.",
            ToolSchema(
                properties = buildJsonObject {
                    put("id", stringSchema())
                    put("editRevision", stringSchema())
                },
                required = listOf("id", "editRevision"),
            ),
            readOnly = false,
            destructive = true,
            idempotent = true,
        ) { arguments ->
            require(arguments.keys.all { it in setOf("id", "editRevision") }) { "Unknown argument" }
            val id = requiredString(arguments, "id")
            val retained = compiler.deleteDocument(id, requiredString(arguments, "editRevision"))
            buildJsonObject {
                put("id", id)
                put("deleted", true)
                put("deploymentRecordsRetained", retained)
            }
        }
        tool(
            server,
            "compilation_start",
            "Compile a saved document at its expected revision in the private compiler process. Returns immediately with a jobId; poll compilation_status. Compilation does not execute the script.",
            ToolSchema(
                properties = buildJsonObject {
                    put("id", stringSchema())
                    put("revision", stringSchema())
                },
                required = listOf("id", "revision"),
            ),
            readOnly = false,
        ) { arguments ->
            require(arguments.keys.all { it in setOf("id", "revision") }) { "Unknown argument" }
            val document = library.load(requiredString(arguments, "id"))
            if (document.revision != requiredString(arguments, "revision")) throw ScriptLibrary.RevisionConflictException(application)
            compilation(compiler.compile(document))
        }
        tool(
            server,
            "compilation_status",
            "Read a compiler job. Without jobId returns the active or most recent job. The last 16 completed jobs are retained in this app process; missing or expired identities return an error.",
            ToolSchema(properties = buildJsonObject { put("jobId", stringSchema()) }),
        ) { arguments ->
            require(arguments.keys.all { it == "jobId" }) { "Unknown argument" }
            compilation(compiler.snapshot(string(arguments, "jobId")))
        }
        tool(
            server,
            "compilation_cancel",
            "Request cancellation of one exact jobId. Poll until complete; cancellation is too late once PUBLISHING starts. Completed jobs are returned unchanged.",
            ToolSchema(properties = buildJsonObject { put("jobId", stringSchema()) }, required = listOf("jobId")),
            readOnly = false,
            destructive = true,
            idempotent = true,
        ) { arguments ->
            require(arguments.keys.all { it == "jobId" }) { "Unknown argument" }
            compilation(compiler.cancelJob(requiredString(arguments, "jobId")))
        }
        artifactTools(server)
        resource(server, "meowscope://status", "Service status") { status() }
        resource(server, "meowscope://documents", "Local documents (first page)") { documents(null, 20) }
        TargetTools.register(this, server, application)
        return server
    }

    private fun artifactTools(server: Server) {
        tool(server, "imported_bundle", "Read the precompiled .dexs selection shared with the app's import/deployment page. Importing does not deploy it.", ToolSchema()) {
            require(it.isEmpty()) { "This tool accepts no arguments" }
            importedBundle()
        }
        tool(
            server,
            "deleted_deployments",
            "List retained deployment records whose local source was deleted. Use id with target session/startup tools; these records cannot be compiled or deployed.",
            ToolSchema(
                properties = buildJsonObject {
                    put("afterId", stringSchema())
                    put(
                        "limit",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", 20)
                        },
                    )
                },
            ),
        ) { arguments ->
            require(arguments.keys.all { it in setOf("afterId", "limit") }) { "Unknown argument" }
            val after = string(arguments, "afterId")?.also(library::validateId)
            val limit = integer(arguments, "limit", 20, 1, 20)
            val remaining = library.deletedDeployments().entries.filter { after == null || it.key > after }
            val page = remaining.take(limit)
            buildJsonObject {
                put(
                    "records",
                    JsonArray(
                        page.map {
                            buildJsonObject {
                                put("id", it.key)
                                put("scriptId", library.scriptId(it.key))
                                put("title", it.value)
                            }
                        },
                    ),
                )
                if (remaining.size > page.size) put("nextCursor", page.last().key)
            }
        }
        tool(
            server,
            "compiled_artifact_read",
            "Export a compiled document as bounded base64 chunks. Every page requires the expected artifactHash from documents_list; offsets count bytes. Verify sha256 after assembling the .dexs.",
            ToolSchema(
                properties = buildJsonObject {
                    put("id", stringSchema())
                    put("sha256", stringSchema())
                    put(
                        "offset",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                        },
                    )
                    put(
                        "limit",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", 65_536)
                        },
                    )
                },
                required = listOf("id", "sha256"),
            ),
        ) { arguments ->
            require(arguments.keys.all { it in setOf("id", "sha256", "offset", "limit") }) { "Unknown argument" }
            val id = requiredString(arguments, "id")
            val digest = requiredString(arguments, "sha256")
            val data = synchronized(library) {
                if (library.load(id).artifactHash != digest) throw ScriptLibrary.RevisionConflictException(application)
                library.openCompiled(id).use { it.readBytes() }
            }
            val offset = integer(arguments, "offset", 0, 0, data.size)
            val end = offset + minOf(integer(arguments, "limit", 65_536, 1, 65_536), data.size - offset)
            buildJsonObject {
                put("id", id)
                put("sha256", digest)
                put("size", data.size)
                put("offset", offset)
                put("data", Base64.encodeToString(data, offset, end - offset, Base64.NO_WRAP))
                put("complete", end == data.size)
                if (end < data.size) put("nextOffset", end)
            }
        }
        tool(
            server,
            "native_attachments_list",
            "List this document's native attachments and the same loading snippets shown in its editor.",
            ToolSchema(properties = buildJsonObject { put("id", stringSchema()) }, required = listOf("id")),
        ) { arguments ->
            require(arguments.keys.all { it == "id" }) { "Unknown argument" }
            val document = library.load(requiredString(arguments, "id"))
            buildJsonObject {
                put("document", metadata(document))
                put(
                    "libraries",
                    JsonArray(
                        document.nativeLibraries.map { attachment ->
                            buildJsonObject {
                                put("name", attachment.name)
                                put("abi", attachment.abi)
                                put("sha256", attachment.sha256)
                                put("size", attachment.size)
                                put("entry", attachment.entry)
                                put("loadingCode", document.nativeLoadingCode(attachment.name))
                            }
                        },
                    ),
                )
            }
        }
        for (operation in listOf("entry", "remove")) {
            val fields = listOf("id", "editRevision", "name") + if (operation == "entry") listOf("enabled") else listOf("abi")
            tool(
                server,
                "native_attachment_$operation",
                if (operation == "entry") {
                    "Change a native attachment's LSP entry flag for all its ABIs. Requires the latest editRevision."
                } else {
                    "Remove one ABI/name attachment using the latest editRevision. Invalidates the compiled artifact."
                },
                ToolSchema(
                    properties = buildJsonObject {
                        for (field in fields) put(field, if (field == "enabled") buildJsonObject { put("type", "boolean") } else stringSchema())
                    },
                    required = fields,
                ),
                readOnly = false,
                destructive = true,
                idempotent = true,
            ) { arguments ->
                require(arguments.keys.all { it in fields }) { "Unknown argument" }
                val id = requiredString(arguments, "id")
                val revision = requiredString(arguments, "editRevision")
                val name = requiredString(arguments, "name")
                val document = synchronized(library) {
                    val current = library.load(id)
                    current.requireEditRevision(revision)
                    if (operation == "entry") {
                        val enabled = (arguments["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                        require(enabled != null) { "enabled must be a boolean" }
                        require(current.nativeLibraries.any { it.name == name }) { "Native attachment not found" }
                        library.nativeEntry(id, name, enabled, revision)
                    } else {
                        val abi = requiredString(arguments, "abi")
                        require(current.nativeLibraries.any { it.name == name && it.abi == abi }) { "Native attachment not found" }
                        library.removeNativeLibrary(id, abi, name, revision)
                    }
                }
                metadata(document)
            }
        }
        tool(
            server,
            "artifact_upload_begin",
            "Begin an upload up to 8 MiB: format=native attaches a .so using required id and editRevision; format=bundle selects a precompiled .dexs on the import page. One upload per listener, expires after five minutes; stopping MCP discards it. No uploaded code is executed.",
            ToolSchema(
                properties = buildJsonObject {
                    for (field in listOf("uploadId", "id", "editRevision", "name", "sha256")) put(field, stringSchema())
                    put(
                        "format",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf("native", "bundle").map(::JsonPrimitive)))
                        },
                    )
                    put(
                        "size",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", ScriptCompiler.MAX_OUTPUT_BYTES)
                        },
                    )
                },
                required = listOf("uploadId", "format", "name", "sha256", "size"),
            ),
            readOnly = false,
            idempotent = true,
        ) { arguments ->
            require(arguments.keys.all { it in setOf("uploadId", "format", "id", "editRevision", "name", "sha256", "size") }) { "Unknown argument" }
            val id = requiredString(arguments, "uploadId").also(library::validateId)
            val format = requiredString(arguments, "format")
            require(format in setOf("native", "bundle")) { "Unknown artifact format" }
            val document = if (format == "native") requiredString(arguments, "id") else ""
            val revision = if (format == "native") requiredString(arguments, "editRevision") else ""
            val name = requiredString(arguments, "name")
            if (format == "native") {
                NativeLibraryFile.path(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "", name)
                library.load(document).requireEditRevision(revision)
            } else {
                require(!arguments.containsKey("id") && !arguments.containsKey("editRevision") && name.endsWith(".dexs")) { "Bundle uploads require a .dexs name and no document selector" }
            }
            val digest = requiredString(arguments, "sha256")
            require(digest.matches(Regex("[a-f0-9]{64}"))) { "Invalid sha256" }
            val size = integer(arguments, "size", 0, 1, ScriptCompiler.MAX_OUTPUT_BYTES)
            require(size >= if (format == "native") 52 else 1) { "Invalid or missing size" }
            synchronized(admission) {
                check(enabled.get()) { "MCP listener stopped" }
                if (artifactUpload?.let { !it.finishing && SystemClock.elapsedRealtime() >= it.expires } == true) artifactUpload = null
                val previous = artifactUpload
                check(previous == null || (previous.id == id && previous.format == format && previous.document == document && previous.revision == revision && previous.name == name && previous.digest == digest && previous.bytes.size == size)) { "Another artifact upload is active" }
                val upload = previous ?: ArtifactUpload(id, format, document, revision, name, digest, size).also { artifactUpload = it }
                uploadStatus(upload)
            }
        }
        tool(
            server,
            "artifact_upload_chunk",
            "Append at most 64 KiB of base64-decoded bytes at offset. Retrying an identical already received chunk is safe; gaps and conflicting bytes are rejected.",
            ToolSchema(
                properties = buildJsonObject {
                    put("uploadId", stringSchema())
                    put("data", stringSchema(87_384))
                    put(
                        "offset",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                            put("maximum", ScriptCompiler.MAX_OUTPUT_BYTES)
                        },
                    )
                },
                required = listOf("uploadId", "offset", "data"),
            ),
            readOnly = false,
            idempotent = true,
        ) { arguments ->
            synchronized(admission) {
                require(arguments.keys.all { it in setOf("uploadId", "offset", "data") } && arguments.containsKey("offset")) { "Unexpected or missing argument" }
                val upload = upload(arguments)
                val offset = integer(arguments, "offset", -1, 0, upload.bytes.size)
                val data = Base64.decode(requiredString(arguments, "data", 87_384), Base64.DEFAULT)
                require(data.size in 1..65_536 && data.size <= upload.bytes.size - offset) { "Invalid chunk size" }
                if (offset == upload.received) {
                    data.copyInto(upload.bytes, offset)
                    upload.received += data.size
                } else {
                    require(offset < upload.received && data.size <= upload.received - offset && data.indices.all { upload.bytes[offset + it] == data[it] }) { "Upload offset or content conflict" }
                }
                uploadStatus(upload)
            }
        }
        for (operation in listOf("status", "finish", "cancel")) {
            tool(
                server,
                "artifact_upload_$operation",
                when (operation) {
                    "finish" -> "Verify upload size and SHA-256. Native format inspects ELF and attaches using the original editRevision; recompile afterward. Bundle format stages the .dexs and selects it on the app's import page. Releases the upload on success or validation failure."
                    "cancel" -> "Discard one exact upload before finishing starts. Does not undo an accepted import."
                    else -> "Read the exact upload's received byte count and remaining lifetime."
                },
                ToolSchema(properties = buildJsonObject { put("uploadId", stringSchema()) }, required = listOf("uploadId")),
                readOnly = operation == "status",
                destructive = operation == "finish",
            ) { arguments ->
                require(arguments.keys.all { it == "uploadId" }) { "Unknown argument" }
                if (operation == "finish") {
                    val upload = synchronized(admission) {
                        upload(arguments).also { it.finishing = true }
                    }
                    try {
                        // Disk and framework I/O must not hold admission: UI stop revokes immediately.
                        require(upload.received == upload.bytes.size && BundleSigner.sha256Hex(upload.bytes) == upload.digest) { "Upload size or SHA-256 mismatch" }
                        if (upload.format == "native") {
                            metadata(library.addNativeLibrary(upload.document, upload.name, upload.bytes, upload.revision))
                        } else {
                            val artifact = ByteArrayInputStream(upload.bytes).use(ControlState.get(application)::stage)
                            ControlState.get(application).selectImportedBundle(artifact, upload.name)
                            artifact.putString("name", upload.name)
                            importedBundle(artifact)
                        }
                    } finally {
                        synchronized(admission) {
                            if (artifactUpload === upload) artifactUpload = null
                        }
                    }
                } else {
                    synchronized(admission) {
                        val upload = upload(arguments, operation == "status")
                        if (operation == "cancel") {
                            artifactUpload = null
                            buildJsonObject { put("canceled", true) }
                        } else {
                            uploadStatus(upload)
                        }
                    }
                }
            }
        }
    }

    private fun importedBundle(artifact: Bundle? = ControlState.get(application).importedBundle()) = buildJsonObject {
        if (artifact == null) {
            put("bundle", JsonNull)
        } else {
            putJsonObject("bundle") {
                put("name", artifact.getString("name"))
                put("file", artifact.getString("file"))
                put("sha256", artifact.getString("sha256"))
                put("size", artifact.getInt("size"))
                put("sdk", artifact.getInt("sdk"))
            }
        }
    }

    private fun upload(arguments: JsonObject, allowFinishing: Boolean = false): ArtifactUpload {
        check(enabled.get()) { "MCP listener stopped" }
        val id = requiredString(arguments, "uploadId")
        if (artifactUpload?.let { !it.finishing && SystemClock.elapsedRealtime() >= it.expires } == true) artifactUpload = null
        val upload = checkNotNull(artifactUpload?.takeIf { it.id == id }) { "Artifact upload is missing or expired" }
        check(allowFinishing || !upload.finishing) { "Artifact import is already finishing; query the document or imported_bundle before retrying" }
        return upload
    }

    private fun uploadStatus(upload: ArtifactUpload) = buildJsonObject {
        put("uploadId", upload.id)
        put("format", upload.format)
        put("id", upload.document)
        put("name", upload.name)
        put("size", upload.bytes.size)
        put("received", upload.received)
        put("finishing", upload.finishing)
        put("expiresInMillis", maxOf(0, upload.expires - SystemClock.elapsedRealtime()))
    }

    internal fun tool(
        server: Server,
        name: String,
        description: String,
        schema: ToolSchema,
        readOnly: Boolean = true,
        destructive: Boolean = false,
        idempotent: Boolean = readOnly,
        outcomeError: (JsonObject) -> Boolean = { false },
        action: (JsonObject) -> JsonObject,
    ) {
        toolNames.add(name)
        server.addTool(
            name = name,
            description = description,
            inputSchema = schema,
            toolAnnotations = ToolAnnotations(readOnlyHint = readOnly, destructiveHint = destructive, idempotentHint = idempotent, openWorldHint = false),
        ) { request ->
            withContext(Dispatchers.IO) {
                try {
                    // Accepted work belongs to app owners and may finish after the listener is stopped.
                    val accepted = synchronized(admission) { enabled.get() }
                    if (!accepted) {
                        result(buildJsonObject { put("error", "service_stopped") }, true)
                    } else {
                        val outcome = action(request.arguments ?: JsonObject(emptyMap()))
                        result(outcome, outcomeError(outcome))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: IllegalArgumentException) {
                    result(
                        buildJsonObject {
                            put("error", "invalid_arguments")
                            put("message", failure.message)
                        },
                        true,
                    )
                } catch (_: FileNotFoundException) {
                    result(buildJsonObject { put("error", "document_not_found") }, true)
                } catch (_: ScriptLibrary.RevisionConflictException) {
                    result(buildJsonObject { put("error", "revision_conflict") }, true)
                } catch (_: CompilationManager.JobNotFoundException) {
                    result(buildJsonObject { put("error", "compilation_not_found") }, true)
                } catch (failure: IllegalStateException) {
                    result(
                        buildJsonObject {
                            put("error", "operation_unavailable")
                            put("message", failure.message)
                        },
                        true,
                    )
                } catch (_: Exception) {
                    result(buildJsonObject { put("error", "operation_failed") }, true)
                }
            }
        }
    }

    private fun result(value: JsonObject, error: Boolean = false) = CallToolResult(
        content = listOf(TextContent(value.toString())),
        structuredContent = value,
        isError = error,
    )

    private fun resource(server: Server, uri: String, name: String, read: () -> JsonObject) {
        server.addResource(uri = uri, name = name, description = name, mimeType = "application/json") { request ->
            withContext(Dispatchers.IO) {
                ReadResourceResult(contents = listOf(TextResourceContents(read().toString(), request.uri, "application/json")))
            }
        }
    }

    private fun status() = buildJsonObject {
        put("name", "MeowScope")
        put("version", BuildConfig.VERSION_NAME)
        put("androidApi", Build.VERSION.SDK_INT)
        put("transport", "streamable-http")
        put("mode", "stateless")
        put("readOnly", false)
        put("tools", JsonArray(toolNames.map(::JsonPrimitive)))
    }

    private fun documents(afterId: String?, limit: Int): JsonObject {
        if (afterId != null) library.validateId(afterId)
        val remaining = library.list().sortedBy { it.id }.filter { afterId == null || it.id > afterId }
        val page = remaining.take(limit)
        return buildJsonObject {
            put("documents", JsonArray(page.map(::metadata)))
            if (remaining.size > page.size) put("nextCursor", page.last().id)
        }
    }

    private fun metadata(document: ScriptLibrary.Document) = buildJsonObject {
        put("id", document.id)
        put("title", document.title)
        put("language", document.language.name)
        put("entry", document.entry)
        put("revision", document.revision)
        put("editRevision", document.editRevision())
        put("compiled", document.compiled())
        put("nativeAttachments", document.nativeLibraries.size)
        put("artifactHash", document.artifactHash)
    }

    private fun readDocument(arguments: JsonObject): JsonObject {
        require(arguments.keys.all { it in setOf("id", "field", "revision", "offset", "limit") }) { "Unknown argument" }
        val id = requireNotNull(string(arguments, "id")) { "id is required" }
        val field = string(arguments, "field") ?: "source"
        require(field == "source" || field == "diagnostics") { "field must be source or diagnostics" }
        val offset = integer(arguments, "offset", 0, 0, Int.MAX_VALUE)
        val limit = integer(arguments, "limit", 4096, 1, 4096)
        val revision = string(arguments, "revision")
        require(offset == 0 || revision != null) { "revision is required after the first page" }
        val document = library.load(id)
        val text = if (field == "source") document.source else document.diagnostics
        // Diagnostics may change without a source edit, so each field has its own content identity.
        val contentRevision = BundleSigner.sha256Hex(text.toByteArray(Charsets.UTF_8))
        require(revision == null || revision == contentRevision) { "Document content changed; read again from offset 0" }
        val count = text.codePointCount(0, text.length)
        require(offset <= count) { "offset exceeds content length" }
        val end = offset + minOf(limit, count - offset)
        return buildJsonObject {
            put("id", id)
            put("field", field)
            put("revision", contentRevision)
            put("documentRevision", document.revision)
            put("editRevision", document.editRevision())
            put("offset", offset)
            put("total", count)
            put("text", text.substring(text.offsetByCodePoints(0, offset), text.offsetByCodePoints(0, end)))
            put("complete", end == count)
            if (end < count) put("nextOffset", end)
        }
    }

    private fun compilation(job: CompilationManager.Snapshot?) = buildJsonObject {
        if (job == null) {
            put("job", JsonNull)
        } else {
            putJsonObject("job") {
                put("jobId", job.jobId())
                put("documentId", job.documentId())
                put("revision", job.revision())
                put("language", job.language().name)
                put("state", job.state().name)
                put("message", job.message())
                put("complete", job.complete())
            }
        }
    }

    private fun stringSchema(max: Int = 128) = buildJsonObject {
        put("type", "string")
        put("maxLength", max)
    }

    private fun requiredString(arguments: JsonObject, name: String, max: Int = 128): String = requireNotNull(string(arguments, name, max)) { "$name is required" }

    private fun string(arguments: JsonObject, name: String, max: Int = 128): String? {
        val value = arguments[name] ?: return null
        require(value is JsonPrimitive && value.isString) { "$name must be a string" }
        require(value.content.length <= max) { "$name is too long" }
        return value.content
    }

    private fun integer(arguments: JsonObject, name: String, default: Int, min: Int, max: Int): Int {
        val value = arguments[name] ?: return default
        require(value is JsonPrimitive && !value.isString) { "$name must be an integer" }
        val number = value.intOrNull
        require(number != null && number in min..max) { "$name must be between $min and $max" }
        return number
    }
}

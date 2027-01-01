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
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import io.github.xiaotong6666.meowscope.control.ControlState
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol
import io.github.xiaotong6666.meowscope.protocol.StartupProfile
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Target operations reuse the controller's dynamic LSP scope and authenticated process inventory. */
class TargetTools private constructor(private val context: Context) {
    private val control = ControlState.get(context)
    private val library = ScriptLibrary.get(context)

    companion object {
        private const val SECONDARY = "io.github.xiaotong6666.meowscope.secondary"
        private const val OBSERVATION_PAGE_LIMIT = 16

        fun register(owner: McpServer, server: Server, context: Context) {
            TargetTools(context).register(owner, server)
        }
    }

    private fun register(owner: McpServer, server: Server) {
        fun add(
            name: String,
            description: String,
            required: List<String> = emptyList(),
            optional: List<String> = emptyList(),
            readOnly: Boolean = true,
            action: (JsonObject) -> JsonObject,
        ) {
            val fields = required + optional
            val integers = setOf("generation", "deadline", "cursor", "limit", "seconds")
            owner.tool(
                server,
                name,
                description + if ("id" in optional && "scriptId" in optional) " Supply exactly one document id or imported scriptId." else "",
                ToolSchema(
                    properties = buildJsonObject {
                        for (field in fields) {
                            put(
                                field,
                                buildJsonObject {
                                    put(
                                        "type",
                                        if (field == "enabled") {
                                            "boolean"
                                        } else if (field in integers) {
                                            "integer"
                                        } else {
                                            "string"
                                        },
                                    )
                                    if (field in integers) {
                                        put(
                                            "minimum",
                                            when (field) {
                                                "cursor" -> 0
                                                "seconds" -> 5
                                                else -> 1
                                            },
                                        )
                                        put(
                                            "maximum",
                                            when (field) {
                                                "limit" -> if (name == "target_events") OBSERVATION_PAGE_LIMIT.toLong() else 32L
                                                "seconds" -> 60L
                                                else -> 9_007_199_254_740_991L
                                            },
                                        )
                                    } else if (field != "enabled") {
                                        put("maxLength", 255)
                                    }
                                },
                            )
                        }
                    },
                    required = required,
                ),
                readOnly = readOnly,
                destructive = !readOnly,
                outcomeError = { result ->
                    val response = result["response"] as? JsonObject ?: result
                    val code = (response["code"] as? JsonPrimitive)?.content
                    code != null && code !in setOf("OK", "APPROVED", "PENDING", "QUEUED", "RUNNING", "WAITING_FOR_TARGET", "ARMED", "DISABLED", "DISABLED_STOP_PENDING", "EXIT_PENDING", "EXIT_UNCONFIRMED", "PROCESS_EXITED", "SUCCEEDED", "LAUNCH_REQUESTED") && !(name == "target_current" && code == "UNKNOWN_SESSION")
                },
            ) { arguments ->
                require(arguments.keys.all { it in fields } && arguments.keys.containsAll(required)) { "Unexpected or missing target arguments" }
                action(arguments)
            }
        }

        add("target_scope_request", "Request dynamic LSP scope for an installed app through the framework's user approval flow. Poll target_scope_result; restart the target after approval if necessary.", listOf("package"), readOnly = false) {
            json(control.requestScope(packageName(it, scoped = false)))
        }
        add("target_scope_result", "Read the standard LSP authorization result for a target request.", listOf("requestId")) {
            json(control.scopeResult(token(it, "requestId")))
        }
        add("target_scope_remove", "Remove a target's scope and stop its sessions using the existing revocation protocol. Retry until cleanup is confirmed.", listOf("package"), readOnly = false) {
            json(control.removeScope(packageName(it, scoped = false)))
        }
        add("target_debug_capabilities", "Read framework support for the optional isolated-child debug extension.") {
            json(control.debugProcessCapabilities())
        }
        add("target_debug_processes", "Enable or disable future isolated children for one scoped target. Returns UNSUPPORTED if the framework lacks this extension.", listOf("package", "enabled"), readOnly = false) {
            val enabled = (it["enabled"] as? JsonPrimitive)?.takeUnless { item -> item.isString }?.booleanOrNull
            require(enabled != null) { "enabled must be boolean" }
            json(control.enableDebugProcesses(packageName(it), enabled))
        }
        add("target_framework_reload", "Request Java framework reload for an exact target instance. The runtime refuses processes that have used native modules; those require process restart.", listOf("instance"), readOnly = false) {
            json(control.reloadFramework(target(token(it, "instance")).getString("instance"), Bundle()))
        }
        add("target_framework_reload_result", "Read a target framework reload result; refresh target identity after success.", listOf("requestId")) {
            json(control.reloadFrameworkResult(token(it, "requestId")))
        }
        add("target_trace_start", "Start the existing root syscall collector for one scoped target. Root approval and kernel support are still required. This does not grant root to the target.", listOf("package"), listOf("numbers", "seconds"), readOnly = false) {
            val options = Bundle()
            options.putString("package", packageName(it))
            if (it.containsKey("numbers")) options.putString("numbers", string(it, "numbers"))
            val seconds = if (it.containsKey("seconds")) number(it, "seconds", 5) else 60
            require(seconds <= 60) { "Target traces are limited to 60 seconds" }
            options.putInt("seconds", seconds.toInt())
            json(control.startRootTrace(options))
        }
        for (operation in listOf("read", "mark", "stop")) {
            add(
                "target_trace_$operation",
                "${operation.replaceFirstChar(Char::uppercase)} one exact target root collector. Read results include existing loss, backpressure and drain evidence.",
                listOf("package", "collector") + if (operation == "mark") listOf("label") else emptyList(),
                listOf("cursor", "limit"),
                readOnly = operation == "read",
            ) { arguments ->
                val pkg = packageName(arguments, scoped = false)
                val query = Bundle()
                query.putString("collector", token(arguments, "collector"))
                page(arguments, query)
                val current = control.rootTrace("read", query)
                if (current.getString("code") != "OK") {
                    json(current)
                } else {
                    require(current.getString("package") == pkg) { "Collector belongs to a different target" }
                    if (operation == "mark") query.putString("label", string(arguments, "label"))
                    json(if (operation == "read") current else control.rootTrace(operation, query))
                }
            }
        }

        add("target_list", "List registered target processes in the authorized LSP scope. Includes controller uptime for command deadlines. Use target_scope_request for an app outside the scope.") {
            val targets = control.inventory().getParcelableArrayList<Bundle>("targets").orEmpty()
                .filter { allowed(it) }
            val framework = control.info()
            buildJsonObject {
                put("framework", json(framework))
                put("targets", JsonArray(targets.map(::json)))
                put("uptimeMillis", SystemClock.elapsedRealtime())
            }
        }
        add("target_describe", "Read the capabilities of one exact target process instance.", listOf("instance")) {
            json(control.route("describe", targetQuery(it)))
        }
        add("target_package_status", "Read the scoped app's Android stopped flag, launcher and registered processes in the controller's Android user. An empty process list is not proof of force-stop.", listOf("package")) {
            json(control.packageStatus(packageName(it)))
        }
        add("target_launch", "Launch the scoped app's default launcher activity in the controller's Android user. Uses authorized su when available; otherwise requests an ordinary Android launch, subject to background-start restrictions (LAUNCH_REQUESTED). Refresh target_list for the new injected instance. Does not stop an existing process.", listOf("package"), readOnly = false) {
            json(control.launchPackage(packageName(it)))
        }
        add("target_stop_package", "Stop a scoped app in the controller's Android user. With authorized su, Android force-stops the whole package and sets stopped=true. Without su, backend=LSP requests self-exit only from captured registered processes; it cannot set the stopped flag or stop uninjected processes. Read target_exit_result for returned instance receipts and target_package_status for package state. Startup profiles are unchanged. Never blindly retry ACTION_UNCONFIRMED.", listOf("package"), readOnly = false) {
            json(control.stopPackage(packageName(it)))
        }
        add("target_current", "Find the current session and generation high-water mark in a target.", listOf("instance"), listOf("id", "scriptId")) {
            json(control.route("current", documentQuery(it)))
        }
        add(
            "target_deploy",
            "Deploy a compiled local document into a target. Supply a new requestId, generation above the current highWater and a deadline within 30 seconds of controller uptime. On uncertain replies poll target_result; do not create another deployment.",
            listOf("instance", "id", "revision", "requestId", "generation", "deadline"),
            readOnly = false,
        ) { arguments ->
            val target = targetQuery(arguments)
            val command = command(arguments, "DEPLOY")
            val artifact = artifact(arguments)
            command.putAll(artifact)
            ControlProtocol.validate(command, SystemClock.elapsedRealtime())
            require(target.getString("instance") == command.getString("instance"))
            submitted(command)
        }
        add(
            "target_bundle_deploy",
            "Deploy the imported .dexs selection into a target. Requires its expected sha256 and an explicit scriptId. Uses the same request/generation/deadline protocol as target_deploy.",
            listOf("instance", "scriptId", "sha256", "requestId", "generation", "deadline"),
            readOnly = false,
        ) { arguments ->
            targetQuery(arguments)
            val command = command(arguments, "DEPLOY")
            command.putAll(importedArtifact(arguments))
            ControlProtocol.validate(command, SystemClock.elapsedRealtime())
            submitted(command)
        }
        add(
            "target_stop",
            "Stop one exact target session. Startup profiles are unchanged; use target_startup_disable to stop future activation as well.",
            listOf("instance", "sessionId", "generation", "requestId", "deadline"),
            listOf("id", "scriptId"),
            readOnly = false,
        ) { arguments ->
            targetQuery(arguments)
            val command = command(arguments, "STOP")
            command.putString("sessionId", token(arguments, "sessionId"))
            ControlProtocol.validate(command, SystemClock.elapsedRealtime())
            submitted(command)
        }
        add("target_result", "Query the outcome of an already submitted request without submitting it again.", listOf("instance", "requestId")) {
            val query = targetQuery(it)
            query.putString("requestId", token(it, "requestId"))
            json(control.route("result", query))
        }
        add("target_session_status", "Read state and cleanup completion for one exact target session.", listOf("instance", "sessionId", "generation"), listOf("id", "scriptId")) {
            json(control.route("status", sessionQuery(it)))
        }
        add("target_logs", "Read a bounded page of target logs. Pass nextCursor to continue; log loss remains visible in the response.", listOf("instance"), listOf("cursor", "limit")) {
            val query = targetQuery(it)
            page(it, query)
            json(control.route("logs", query))
        }
        add(
            "target_events",
            "Read at most 16 managed observation events for one exact target session. Continue from the last event's sequence; latest is the history high-water mark, not a page cursor.",
            listOf("instance", "sessionId", "generation"),
            listOf("id", "scriptId", "cursor", "limit"),
        ) {
            val query = sessionQuery(it)
            page(it, query, OBSERVATION_PAGE_LIMIT)
            json(control.route("events", query))
        }
        add("target_startup_list", "Read startup profiles for one installed target application.", listOf("package")) {
            val pkg = packageName(it, scoped = false)
            val result = control.startupProfiles()
            val profiles = StartupProfile.decode(result.getString("profiles")).filter { profile -> profile.packageName == pkg }
            result.remove("profiles")
            buildJsonObject {
                for ((key, value) in json(result)) put(key, value)
                put(
                    "profiles",
                    JsonArray(
                        profiles.map { profile ->
                            buildJsonObject {
                                put("package", profile.packageName)
                                put("process", profile.processName)
                                put("scriptId", profile.scriptId)
                                put("generation", profile.generation)
                                put("revision", profile.revision)
                                put("sha256", profile.sha256)
                                put("size", profile.size)
                                put("stage", profile.stage.name)
                                put("userId", profile.userId)
                                put("file", profile.file)
                            }
                        },
                    ),
                )
            }
        }
        add(
            "target_startup_publish",
            "Publish a compiled document for a scoped target's next start. stage is PACKAGE_READY or PACKAGE_LOADED. Optional endInstance uses the existing publish-then-terminate IPC operation; process defaults to the package.",
            listOf("package", "id", "revision", "generation", "stage"),
            listOf("process", "endInstance"),
            readOnly = false,
        ) { arguments ->
            startup(arguments, false)
        }
        add(
            "target_bundle_startup_publish",
            "Publish the imported .dexs selection for a scoped target's next start, optionally ending the exact current instance. Supply its sha256, an explicit scriptId and PACKAGE_READY or PACKAGE_LOADED stage.",
            listOf("package", "scriptId", "sha256", "generation", "stage"),
            listOf("process", "endInstance"),
            readOnly = false,
        ) { arguments ->
            startup(arguments, true)
        }
        add("target_startup_disable", "Disable a target startup profile and request stop of its matching sessions. Supply exactly one document id or imported scriptId.", listOf("package"), listOf("id", "scriptId", "process"), readOnly = false) {
            val pkg = packageName(it, scoped = false)
            json(control.disableStartup(pkg, process(it, pkg), scriptId(it)))
        }
        add("target_terminate", "Ask the injected target endpoint to end its own exact process. Does not mark the package force-stopped or disable startup profiles. Poll target_exit_result if exit is unconfirmed.", listOf("instance"), readOnly = false) {
            val selected = target(token(it, "instance"))
            json(control.terminateTarget(selected.getString("instance")))
        }
        add("target_exit_result", "Read the original target process death receipt; never targets a replacement PID.", listOf("instance")) {
            json(control.processExitResult(token(it, "instance")))
        }
        add("fixture_probe", "Invoke the secondary fixture's fixed value, phases or analysis oracle. This also starts its process if needed.", listOf("operation"), readOnly = false) {
            val pm = context.packageManager
            val application = pm.getApplicationInfo(SECONDARY, 0)
            require(application.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 && pm.checkSignatures(context.packageName, SECONDARY) == PackageManager.SIGNATURE_MATCH) { "Fixture must be debuggable and signed with the controller's certificate" }
            val operation = string(it, "operation")
            require(operation in setOf("value", "phases", "analysis")) { "Unknown fixture oracle" }
            val uri = Uri.parse("content://$SECONDARY.observe")
            val provider = context.contentResolver.acquireUnstableContentProviderClient(uri)
                ?: error("Fixture provider unavailable")
            provider.use { json(requireNotNull(it.call(operation, null, null))) }
        }
    }

    private fun verifyPackage(pkg: String, scoped: Boolean = true): ApplicationInfo {
        val application = context.packageManager.getApplicationInfo(pkg, 0)
        require(!scoped || pkg in control.info().getStringArrayList("scope").orEmpty()) { "Target is not in LSP scope; use target_scope_request and await approval" }
        return application
    }

    private fun allowed(target: Bundle): Boolean = try {
        val pkg = requireNotNull(target.getString("package"))
        val application = verifyPackage(pkg)
        val process = target.getString("process", "")
        val app = target.getInt("uid") == application.uid
        val child = target.getInt("ownerUid", -1) == application.uid && target.getString("role") in setOf("ISOLATED_CHILD", "APP_ZYGOTE_CHILD")
        (app || child) && (process == pkg || process.startsWith("$pkg:"))
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun target(instance: String): Bundle {
        val target = control.inventory().getParcelableArrayList<Bundle>("targets").orEmpty()
            .firstOrNull { it.getString("instance") == instance }
        require(target != null && allowed(target)) { "Target instance is unavailable" }
        return target
    }

    private fun targetQuery(arguments: JsonObject) = Bundle().apply {
        val instance = token(arguments, "instance")
        target(instance)
        putString("instance", instance)
    }

    private fun documentQuery(arguments: JsonObject) = targetQuery(arguments).apply {
        putString("scriptId", scriptId(arguments))
    }

    private fun sessionQuery(arguments: JsonObject) = documentQuery(arguments).apply {
        putString("sessionId", token(arguments, "sessionId"))
        putLong("generation", number(arguments, "generation", 1))
    }

    private fun page(arguments: JsonObject, query: Bundle, maximum: Int = 32) {
        query.putLong("cursor", if (arguments.containsKey("cursor")) number(arguments, "cursor", 0) else 0)
        val limit = if (arguments.containsKey("limit")) number(arguments, "limit", 1) else 16
        require(limit <= maximum) { "limit must be at most $maximum" }
        query.putInt("limit", limit.toInt())
    }

    // Authorization requests and post-revocation cleanup must remain usable outside the current scope.
    private fun packageName(arguments: JsonObject, scoped: Boolean = true) = string(arguments, "package").also { verifyPackage(it, scoped) }

    private fun process(arguments: JsonObject, pkg: String): String {
        val process = if (arguments.containsKey("process")) string(arguments, "process") else pkg
        require(process == "*" || process == pkg || process.startsWith("$pkg:")) { "Process must belong to the selected target" }
        return process
    }

    private fun scriptId(arguments: JsonObject): String {
        require(arguments.containsKey("id") != arguments.containsKey("scriptId")) { "Supply exactly one id or scriptId" }
        return if (arguments.containsKey("id")) {
            library.scriptId(string(arguments, "id"))
        } else {
            string(arguments, "scriptId").also(ControlProtocol::scriptId)
        }
    }

    private fun importedArtifact(arguments: JsonObject): Bundle {
        val artifact = checkNotNull(control.importedBundle()) { "No imported .dexs selection" }
        require(artifact.getString("sha256") == string(arguments, "sha256")) { "Imported bundle changed; read imported_bundle again" }
        artifact.remove("name")
        return artifact
    }

    private fun startup(arguments: JsonObject, imported: Boolean): JsonObject {
        val pkg = packageName(arguments)
        val process = process(arguments, pkg)
        val stage = StartupProfile.Stage.valueOf(string(arguments, "stage"))
        val id = scriptId(arguments)
        val generation = number(arguments, "generation", 1)
        val instance = if (arguments.containsKey("endInstance")) token(arguments, "endInstance") else null
        if (instance != null) {
            val selected = target(instance)
            require(pkg == selected.getString("package") && (process == "*" || process == selected.getString("process"))) { "Startup selector does not match the target instance" }
        }
        val config = if (imported) importedArtifact(arguments) else artifact(arguments)
        config.putInt("startupSdk", 1)
        config.putString("package", pkg)
        config.putString("process", process)
        config.putString("scriptId", id)
        config.putLong("generation", generation)
        config.putString("stage", stage.name)
        return json(if (instance == null) control.armStartup(config) else control.armStartupAndTerminate(instance, config))
    }

    private fun artifact(arguments: JsonObject): Bundle {
        val id = string(arguments, "id")
        val input = synchronized(library) {
            val document = library.load(id)
            if (document.revision != string(arguments, "revision")) throw ScriptLibrary.RevisionConflictException(context)
            library.rememberDeployment(id)
            library.openCompiled(id)
        }
        return input.use(control::stage)
    }

    private fun command(arguments: JsonObject, action: String) = ControlProtocol.command(
        action,
        token(arguments, "instance"),
        scriptId(arguments),
        number(arguments, "generation", 1),
    ).apply {
        putString("requestId", token(arguments, "requestId"))
        val deadline = number(arguments, "deadline", 1)
        require(deadline - SystemClock.elapsedRealtime() in 0..30_000) { "Command deadline must be within 30 seconds of controller uptime" }
        putLong("deadline", deadline)
    }

    private fun submitted(command: Bundle) = buildJsonObject {
        val receipt = Bundle(command)
        for (field in listOf("file", "sha256", "size", "sdk")) receipt.remove(field)
        put("request", json(receipt))
        put("response", json(control.route("submit", command)))
    }

    private fun string(arguments: JsonObject, name: String): String {
        val value = arguments[name]
        require(value is JsonPrimitive && value.isString && value.content.length in 1..255) { "Invalid $name" }
        return value.content
    }

    private fun token(arguments: JsonObject, name: String) = string(arguments, name).also(ControlProtocol::token)

    private fun number(arguments: JsonObject, name: String, minimum: Long): Long {
        val value = arguments[name]
        require(value is JsonPrimitive && !value.isString) { "Invalid $name" }
        return requireNotNull(value.longOrNull?.takeIf { it in minimum..9_007_199_254_740_991L }) { "Invalid $name" }
    }

    private fun json(bundle: Bundle): JsonObject = value(bundle, 0) as JsonObject

    private fun value(input: Any?, depth: Int): JsonElement {
        require(depth <= 6) { "Target reply is too deeply nested" }
        return when (input) {
            null -> JsonNull

            is String -> {
                require(input.length <= 64 * 1024) { "Target reply string exceeds limit" }
                JsonPrimitive(input)
            }

            is Boolean -> JsonPrimitive(input)

            is Int -> JsonPrimitive(input)

            is Long -> JsonPrimitive(input)

            is Bundle -> {
                require(input.size() <= 128) { "Target reply has too many fields" }
                buildJsonObject { for (key in input.keySet().sorted()) put(key, value(input.get(key), depth + 1)) }
            }

            is List<*> -> {
                require(input.size <= 128) { "Target reply list exceeds limit" }
                JsonArray(input.map { value(it, depth + 1) })
            }

            else -> error("Non-primitive target reply")
        }
    }
}

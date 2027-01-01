#!/usr/bin/env python3

# Copyright 2026-2027 XiaoTong6666
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
# SPDX-License-Identifier: Apache-2.0

"""Exercise the Android HTTP endpoint with the official Python MCP client."""

import argparse
import asyncio
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import shlex
import subprocess
import sys
import time
import uuid
import zipfile

import httpx2
from mcp import Client, ClientSession
from mcp.client.streamable_http import streamable_http_client

PACKAGE = "io.github.xiaotong6666.meowscope"
ROOT = Path(__file__).resolve().parents[2]
READ_TOOLS = {
    "meowscope_status",
    "documents_list",
    "document_read",
    "compilation_status",
    "native_attachments_list",
    "artifact_upload_status",
    "imported_bundle",
    "compiled_artifact_read",
    "deleted_deployments",
    "target_list",
    "target_package_status",
    "target_describe",
    "target_current",
    "target_result",
    "target_session_status",
    "target_logs",
    "target_events",
    "target_startup_list",
    "target_exit_result",
    "target_scope_result",
    "target_debug_capabilities",
    "target_framework_reload_result",
    "target_trace_read",
}
TOOLS = READ_TOOLS | {
    "document_create",
    "document_save",
    "document_delete",
    "compilation_start",
    "compilation_cancel",
    "native_attachment_entry",
    "native_attachment_remove",
    "artifact_upload_begin",
    "artifact_upload_chunk",
    "artifact_upload_finish",
    "artifact_upload_cancel",
    "target_deploy",
    "target_bundle_deploy",
    "target_bundle_startup_publish",
    "target_stop",
    "target_startup_publish",
    "target_startup_disable",
    "target_terminate",
    "target_launch",
    "target_stop_package",
    "fixture_probe",
    "target_scope_request",
    "target_scope_remove",
    "target_debug_processes",
    "target_framework_reload",
    "target_trace_start",
    "target_trace_mark",
    "target_trace_stop",
}


class Acceptance:
    def __init__(self, args):
        self.args = args
        sdk = Path(os.environ.get("ANDROID_HOME", "/opt/android-sdk"))
        self.adb = [str(sdk / "platform-tools/adb"), "-s", args.serial]
        self.run_id = str(uuid.uuid4())
        self.fixture_path = f"cache/mcp-{self.run_id}"
        self.process = None
        self.forward = None
        self.checks = 0
        self.created = []
        self.fixture_scope = None
        self.added_scope = []
        self.restart_upload = None

    async def exercise_attachments(self, session):
        document = await self.document(session, self.created[0]["id"])
        with zipfile.ZipFile(ROOT / "build/lsp-native-fixture/lsp-native.dexs") as bundle:
            data = bundle.read("lib/x86_64/libmeowscope_lsp_fixture.so")
        digest = hashlib.sha256(data).hexdigest()

        async def begin(document):
            upload = str(uuid.uuid4())
            arguments = {
                "uploadId": upload,
                "format": "native",
                "id": document["id"],
                "editRevision": document["editRevision"],
                "name": "libmcp_attachment.so",
                "size": len(data),
                "sha256": digest,
            }
            result = await self.call(session, "artifact_upload_begin", arguments)
            self.check(result["received"] == 0, "Upload did not start empty")
            self.check(
                (await self.call(session, "artifact_upload_begin", arguments))[
                    "uploadId"
                ]
                == upload,
                "Upload retry duplicated state",
            )
            return upload

        async def send(upload):
            for offset in range(0, len(data), 65536):
                chunk = data[offset : offset + 65536]
                args = {
                    "uploadId": upload,
                    "offset": offset,
                    "data": base64.b64encode(chunk).decode(),
                }
                first = await self.call(session, "artifact_upload_chunk", args)
                replay = await self.call(session, "artifact_upload_chunk", args)
                self.check(
                    first["received"] == replay["received"] == offset + len(chunk),
                    "Chunk retry changed upload offset",
                )

        upload = await begin(document)
        await self.call(
            session,
            "artifact_upload_chunk",
            {
                "uploadId": upload,
                "offset": 1,
                "data": base64.b64encode(data[:16]).decode(),
            },
            error=True,
        )
        await self.call(
            session, "artifact_upload_finish", {"uploadId": upload}, error=True
        )
        await self.call(
            session, "artifact_upload_status", {"uploadId": upload}, error=True
        )
        upload = await begin(document)
        await send(upload)
        await self.call(
            session,
            "artifact_upload_chunk",
            {
                "uploadId": upload,
                "offset": 0,
                "data": base64.b64encode(b"wrong").decode(),
            },
            error=True,
        )
        source = (await self.call(session, "document_read", {"id": document["id"]}))[
            "text"
        ]
        newer = await self.save_document(
            session, document, source, "MCP attachment revision"
        )
        conflict = await self.call(
            session, "artifact_upload_finish", {"uploadId": upload}, error=True
        )
        self.check(
            conflict["error"] == "revision_conflict",
            "Upload overwrote a newer document",
        )
        upload = await begin(newer)
        await send(upload)
        attached = await self.call(
            session, "artifact_upload_finish", {"uploadId": upload}
        )
        self.check(
            attached["nativeAttachments"] == 1 and not attached["compiled"],
            "Attachment import did not invalidate the artifact",
        )
        listed = await self.call(
            session, "native_attachments_list", {"id": document["id"]}
        )
        library = listed["libraries"][0]
        self.check(
            library["abi"] == "x86_64"
            and library["sha256"] == digest
            and "System.loadLibrary" in library["loadingCode"],
            "ELF metadata or loading snippet mismatch",
        )
        await self.call(
            session,
            "native_attachment_entry",
            {
                "id": document["id"],
                "editRevision": newer["editRevision"],
                "name": library["name"],
                "enabled": False,
            },
            error=True,
        )
        attached = await self.call(
            session,
            "native_attachment_entry",
            {
                "id": document["id"],
                "editRevision": attached["editRevision"],
                "name": library["name"],
                "enabled": False,
            },
        )
        removed = await self.call(
            session,
            "native_attachment_remove",
            {
                "id": document["id"],
                "editRevision": attached["editRevision"],
                "name": library["name"],
                "abi": library["abi"],
            },
        )
        self.check(
            removed["nativeAttachments"] == 0, "Native attachment was not removed"
        )
        upload = await begin(removed)
        await self.call(session, "artifact_upload_cancel", {"uploadId": upload})
        await self.call(
            session, "artifact_upload_status", {"uploadId": upload}, error=True
        )
        self.restart_upload = await begin(removed)

    def scope_command(self, *args):
        command = shlex.join((self.args.lsp_cli, *args))
        return self.command("shell", "su", "-c", command).stdout

    def setup_fixtures(self):
        self.fixture_scope = json.loads(
            self.scope_command("scope", "--json", "ls", PACKAGE)
        )["data"]
        for suffix, apk in (
            ("testtarget", "test-target"),
            ("secondary", "test-secondary"),
        ):
            target = PACKAGE + "." + suffix
            self.command(
                "install",
                "-r",
                str(ROOT / apk / "build/outputs/apk/debug" / (apk + "-debug.apk")),
            )
            if not any(
                row["APP_PACKAGE"] == target and row["USER_ID"] == 0
                for row in self.fixture_scope
            ):
                self.added_scope.append(target)
                self.check(
                    "Successfully"
                    in self.scope_command("scope", "add", PACKAGE, target + "/0"),
                    "Fixture scope was not added",
                )
            self.command("shell", "am", "force-stop", target)

    def restore_fixtures(self):
        if self.fixture_scope is None:
            return
        for suffix in ("testtarget", "secondary"):
            self.command("shell", "am", "force-stop", PACKAGE + "." + suffix)
        for target in self.added_scope:
            self.check(
                "Successfully"
                in self.scope_command("scope", "rm", PACKAGE, target + "/0"),
                "Fixture scope was not restored",
            )
        actual = json.loads(self.scope_command("scope", "--json", "ls", PACKAGE))[
            "data"
        ]
        key = lambda row: (row["APP_PACKAGE"], row["USER_ID"])
        self.check(
            sorted(map(key, actual)) == sorted(map(key, self.fixture_scope)),
            "Original scope changed",
        )
        self.fixture_scope = None

    def cleanup(self, force=False):
        receipt = self.private_file("ls", ".json", check=False)
        if receipt.returncode != 0 and not force:
            return
        result = self.command(
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "phase",
            "mcp-cleanup",
            "-e",
            "mcpRun",
            self.run_id,
            PACKAGE + ".test/" + PACKAGE + ".control.ControlInstrumentation",
        )
        self.check(
            "MCP CLEANUP" in result.stdout, "Fixture cleanup failed: " + result.stdout
        )

    def command(self, *args, check=True):
        marker = None
        if args[0] == "shell":
            # Match adb-test-transport.cjs: some wireless adbd versions lose shell-v2 exit packets.
            marker = "__MEOWSCOPE_EXIT_" + uuid.uuid4().hex + "__="
            script = (
                shlex.join(args[1:])
                + '; meowscope_status=$?; printf "\\n'
                + marker
                + '%s\\n" "$meowscope_status"'
            )
            args = ("shell", "-n", "-x", script)
        result = subprocess.run(
            [*self.adb, *args],
            stdin=subprocess.DEVNULL,
            text=True,
            capture_output=True,
            timeout=120,
            check=False,
        )
        if marker and result.returncode == 0:
            output, found, status = result.stdout.rpartition("\n" + marker)
            if found and status.strip().isdigit() and 0 <= int(status.strip()) <= 255:
                result.stdout = output
                result.returncode = int(status.strip())
            else:
                result.returncode = 1
                result.stderr += "\nMissing checked remote exit status\n"
        if check:
            result.check_returncode()
        return result

    def private_file(self, operation, suffix, **kwargs):
        path = self.fixture_path + suffix
        if self.args.root_receipts:
            script = shlex.join((operation, "/data/user/0/" + PACKAGE + "/" + path))
            return self.command("shell", "su", "-c", script, **kwargs)
        return self.command("shell", "run-as", PACKAGE, operation, path, **kwargs)

    def check(self, condition, message):
        if not condition:
            raise AssertionError(message)
        self.checks += 1

    def fixture(self, phase):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(
                    "MCP fixture exited: " + self.process.communicate()[0]
                )
            result = self.private_file("cat", ".json", check=False)
            if result.returncode == 0:
                value = json.loads(result.stdout)
                if value["phase"] == phase:
                    return value
            time.sleep(0.2)
        raise TimeoutError("MCP fixture did not reach " + phase)

    def signal(self, action, check=True):
        path = self.fixture_path + ".command"
        if self.args.root_receipts:
            path = "/data/user/0/" + PACKAGE + "/" + path
        script = (
            "printf '%s\\n' " + shlex.quote(action) + " > " + shlex.quote(path + ".tmp")
        )
        script += " && mv " + shlex.quote(path + ".tmp") + " " + shlex.quote(path)
        if self.args.root_receipts:
            self.command("shell", "su", "-c", "umask 022; " + script, check=check)
        else:
            self.command("shell", "run-as", PACKAGE, "sh", "-c", script, check=check)

    def wire(self, url, token, method="POST", headers=None, body=None):
        request_headers = {
            "Accept": "application/json, text/event-stream",
            "MCP-Protocol-Version": "2025-11-25",
        }
        if token is not None:
            request_headers["Authorization"] = "Bearer " + token
        request_headers.update(headers or {})
        with httpx2.Client(timeout=10, trust_env=False) as client:
            return client.request(method, url, headers=request_headers, json=body)

    async def call(self, session, name, arguments=None, error=False):
        result = (await session.call_tool(name, arguments or {})).model_dump(
            by_alias=True
        )
        value = result.get("structuredContent")
        self.check(isinstance(value, dict), "Missing structured result: " + name)
        expected_error = (
            (value.get("response", value).get("code") in error)
            if isinstance(error, tuple)
            else error
        )
        self.check(
            bool(result.get("isError")) == expected_error,
            "Incorrect tool error flag: " + name + " " + json.dumps(value),
        )
        self.check(
            json.loads(result["content"][0]["text"]) == value,
            "Text and structured result differ",
        )
        return value

    async def document(self, session, identity):
        page = await self.call(session, "documents_list")
        while True:
            for document in page["documents"]:
                if document["id"] == identity:
                    return document
            if "nextCursor" not in page:
                raise AssertionError("Document missing from library")
            page = await self.call(
                session, "documents_list", {"afterId": page["nextCursor"]}
            )

    async def wait_compilation(self, session, job, expected):
        deadline = time.monotonic() + 210
        while time.monotonic() < deadline:
            result = await self.call(
                session, "compilation_status", {"jobId": job["jobId"]}
            )
            current = result["job"]
            self.check(
                current["documentId"] == job["documentId"]
                and current["revision"] == job["revision"],
                "Compiler job identity changed",
            )
            if current["complete"]:
                self.check(
                    current["state"] == expected,
                    "Unexpected compiler result: " + json.dumps(current),
                )
                print(
                    f"Compilation {current['language']}: {current['state']}", flush=True
                )
                return current
            await asyncio.sleep(0.5)
        raise TimeoutError("Compiler job did not drain")

    async def start_compilation(self, session, document):
        result = await self.call(
            session,
            "compilation_start",
            {"id": document["id"], "revision": document["revision"]},
        )
        job = result["job"]
        self.check(
            not job["complete"] and job["state"] == "COMPILING",
            "Compilation did not return an asynchronous job",
        )
        return job

    async def save_document(self, session, document, source, title=None, error=False):
        return await self.call(
            session,
            "document_save",
            {
                "id": document["id"],
                "editRevision": document["editRevision"],
                "title": title or document["title"],
                "entry": document["entry"],
                "source": source,
            },
            error=error,
        )

    async def exercise_compiler(self, session):
        identities = [str(uuid.uuid4()) for _ in range(4)]
        self.signal("track:" + ",".join(identities))
        self.fixture("tracked")
        sources = {}
        for language, identity in zip(("JAVA", "KOTLIN", "C", "CPP"), identities):
            args = {"id": identity, "language": language}
            document = await self.call(session, "document_create", args)
            self.created.append(document)
            self.check(
                document == await self.call(session, "document_create", args),
                "Create retry changed the document",
            )
            source = (await self.call(session, "document_read", {"id": identity}))[
                "text"
            ]
            sources[language] = source
            changed = await self.save_document(
                session, document, source, "MCP " + language
            )
            self.check(
                changed["revision"] == document["revision"]
                and changed["editRevision"] != document["editRevision"],
                "Title edit was not protected independently of compilation",
            )
            conflict = await self.save_document(
                session, document, source, "stale title", error=True
            )
            self.check(
                conflict["error"] == "revision_conflict", "Stale save was accepted"
            )
            conflict = await self.call(
                session,
                "document_delete",
                {"id": identity, "editRevision": document["editRevision"]},
                error=True,
            )
            self.check(
                conflict["error"] == "revision_conflict", "Stale delete was accepted"
            )
            job = await self.start_compilation(session, changed)
            await self.wait_compilation(session, job, "SUCCEEDED")
            self.check(
                (await self.document(session, identity))["compiled"],
                "Successful job did not publish artifact",
            )
        self.signal("verify-builds")
        self.fixture("verified-builds")
        await self.exercise_exports(session)

        kotlin = await self.document(session, identities[1])
        source = sources["KOTLIN"]
        first = await self.start_compilation(session, kotlin)
        busy = await self.call(
            session,
            "compilation_start",
            {"id": kotlin["id"], "revision": kotlin["revision"]},
            error=True,
        )
        self.check(
            busy["error"] == "operation_unavailable", "Second compiler was admitted"
        )
        await self.call(session, "compilation_cancel", {"jobId": first["jobId"]})
        await self.wait_compilation(session, first, "CANCELED")
        self.check(
            (await self.document(session, kotlin["id"]))["compiled"],
            "Cancel removed the published artifact",
        )

        second = await self.start_compilation(session, kotlin)
        stale = await self.call(
            session, "compilation_cancel", {"jobId": first["jobId"]}
        )
        self.check(
            stale["job"]["state"] == "CANCELED", "Old cancellation changed job identity"
        )
        current = await self.call(
            session, "compilation_status", {"jobId": second["jobId"]}
        )
        self.check(
            current["job"]["state"] != "CANCELING",
            "Old cancellation canceled a newer job",
        )
        changed = await self.save_document(
            session, kotlin, source + "\n// newer source\n"
        )
        await self.wait_compilation(session, second, "SUPERSEDED")
        conflict = await self.call(
            session,
            "compilation_start",
            {"id": kotlin["id"], "revision": kotlin["revision"]},
            error=True,
        )
        self.check(conflict["error"] == "revision_conflict", "Stale source compiled")

        invalid = await self.save_document(session, changed, "invalid Kotlin source")
        failed = await self.start_compilation(session, invalid)
        await self.wait_compilation(session, failed, "FAILED")
        diagnostics = await self.call(
            session, "document_read", {"id": kotlin["id"], "field": "diagnostics"}
        )
        self.check(
            bool(json.loads(diagnostics["text"])),
            "Compile failure produced no diagnostics",
        )
        restored = await self.save_document(session, invalid, source)
        recovery = await self.start_compilation(session, restored)
        await self.wait_compilation(session, recovery, "SUCCEEDED")
        unknown = await self.call(
            session, "compilation_cancel", {"jobId": str(uuid.uuid4())}, error=True
        )
        self.check(
            unknown["error"] == "compilation_not_found",
            "Unknown cancellation did not fail closed",
        )
        # The app owns this job, so an HTTP disconnect and listener restart must not discard it.
        return await self.start_compilation(session, restored)

    async def read_artifact(self, session, document):
        content = bytearray()
        while True:
            page = await self.call(
                session,
                "compiled_artifact_read",
                {
                    "id": document["id"],
                    "sha256": document["artifactHash"],
                    "offset": len(content),
                    "limit": 16384,
                },
            )
            self.check(page["offset"] == len(content), "Artifact page skipped bytes")
            content.extend(base64.b64decode(page["data"], validate=True))
            if page["complete"]:
                self.check(len(content) == page["size"], "Artifact length mismatch")
                break
            self.check(page["nextOffset"] == len(content), "Artifact cursor mismatch")
        self.check(
            hashlib.sha256(content).hexdigest() == document["artifactHash"],
            "Exported artifact hash mismatch",
        )
        return bytes(content)

    async def exercise_exports(self, session):
        for created in self.created:
            document = await self.document(session, created["id"])
            data = await self.read_artifact(session, document)
            self.check(data[:2] == b"PK", "Export is not a .dexs archive")
            await self.call(
                session,
                "compiled_artifact_read",
                {
                    "id": document["id"],
                    "sha256": "0" * 64,
                },
                error=True,
            )

    async def exercise_bundle(self, session):
        document = await self.document(session, self.created[0]["id"])
        data = await self.read_artifact(session, document)
        upload = str(uuid.uuid4())
        await self.call(
            session,
            "artifact_upload_begin",
            {
                "uploadId": upload,
                "format": "bundle",
                "name": "fixture.dexs",
                "sha256": document["artifactHash"],
                "size": len(data),
            },
        )
        for offset in range(0, len(data), 65536):
            await self.call(
                session,
                "artifact_upload_chunk",
                {
                    "uploadId": upload,
                    "offset": offset,
                    "data": base64.b64encode(data[offset : offset + 65536]).decode(),
                },
            )
        imported = await self.call(
            session, "artifact_upload_finish", {"uploadId": upload}
        )
        self.check(
            imported == await self.call(session, "imported_bundle"),
            "Imported selection did not persist",
        )
        self.check(
            imported["bundle"]["sha256"] == document["artifactHash"],
            "Imported bundle hash changed",
        )
        script = "local." + document["id"]
        pkg = PACKAGE + ".secondary"
        baseline = "MEOWSCOPE_DEPLOYMENT_TARGETx"
        await self.call(session, "fixture_probe", {"operation": "value"})
        target, now = await self.fixture_target(session)
        current = await self.fixture_read(
            session,
            "target_current",
            {
                "instance": target["instance"],
                "scriptId": script,
            },
        )
        generation = max(current.get("highWater", 0), current.get("generation", 0)) + 1
        arguments = {
            "instance": target["instance"],
            "scriptId": script,
            "sha256": document["artifactHash"],
            "requestId": str(uuid.uuid4()),
            "generation": generation,
            "deadline": now + 15000,
        }
        await self.call(
            session,
            "target_bundle_deploy",
            {
                **arguments,
                "sha256": "0" * 64,
            },
            error=True,
        )
        active = await self.fixture_submit(session, "target_bundle_deploy", arguments)
        self.check(active["state"] == "ACTIVE", "Imported deployment did not activate")
        self.check(
            (await self.call(session, "fixture_probe", {"operation": "value"}))["value"]
            == "mcp-java{" + baseline + "}",
            "Imported hook had no effect",
        )
        await self.stop_fixture_session(session, {"scriptId": script}, active, target)
        armed = await self.call(
            session,
            "target_bundle_startup_publish",
            {
                "package": pkg,
                "scriptId": script,
                "sha256": document["artifactHash"],
                "generation": generation + 1,
                "stage": "PACKAGE_READY",
                "endInstance": target["instance"],
            },
        )
        self.check(armed.get("startupArmed"), "Imported startup was not armed")
        await self.exit_fixture(session, target, armed)
        self.check(
            (await self.call(session, "fixture_probe", {"operation": "value"}))["value"]
            == "mcp-java{" + baseline + "}",
            "Imported startup hook had no effect",
        )
        fresh, _ = await self.fixture_target(session, target["instance"])
        active = await self.fixture_read(
            session,
            "target_current",
            {
                "instance": fresh["instance"],
                "scriptId": script,
            },
        )
        self.check(active["state"] == "ACTIVE", "Imported startup session missing")
        disabled = await self.call(
            session,
            "target_startup_disable",
            {
                "package": pkg,
                "scriptId": script,
            },
        )
        self.check(
            disabled["code"] in ("DISABLED", "DISABLED_STOP_PENDING"),
            "Imported startup was not disabled",
        )
        await self.stop_fixture_session(session, {"scriptId": script}, active, fresh)
        await self.exit_fixture(session, fresh)
        print("Imported bundle: export, upload, live, startup, stop PASS", flush=True)

    async def fixture_target(self, session, previous=None):
        for _ in range(80):
            inventory = await self.call(session, "target_list")
            for target in inventory["targets"]:
                if (
                    target["package"] == PACKAGE + ".secondary"
                    and target["process"] == target["package"]
                    and target["instance"] != previous
                ):
                    return target, inventory["uptimeMillis"]
            await asyncio.sleep(0.2)
        raise TimeoutError("Injected secondary fixture was not registered")

    async def fixture_read(self, session, name, arguments):
        for _ in range(80):
            result = await self.call(session, name, arguments)
            if result.get("code") != "WAITING_FOR_TARGET":
                return result
            await asyncio.sleep(0.1)
        raise TimeoutError("Fixture did not reply: " + name)

    async def fixture_submit(self, session, name, arguments, accepted=("OK",)):
        result = await self.call(session, name, arguments, error=("STALE_SESSION",))
        request = result["request"]
        response = result["response"]
        for _ in range(150):
            if response.get("code") not in ("QUEUED", "RUNNING", "WAITING_FOR_TARGET"):
                self.check(
                    response.get("code") in accepted,
                    "Fixture command failed: " + json.dumps(response),
                )
                return response
            await asyncio.sleep(0.1)
            response = await self.call(
                session,
                "target_result",
                {"instance": request["instance"], "requestId": request["requestId"]},
                error=("STALE_SESSION",),
            )
        raise TimeoutError("Fixture command outcome remained unknown")

    async def stop_fixture_session(self, session, document, current, target):
        inventory = await self.call(session, "target_list")
        args = {
            "instance": target["instance"],
            **({"id": document["id"]} if "id" in document else document),
            "sessionId": current["sessionId"],
            "generation": current["generation"],
        }
        await self.fixture_submit(
            session,
            "target_stop",
            {
                **args,
                "requestId": str(uuid.uuid4()),
                "deadline": inventory["uptimeMillis"] + 15000,
            },
            accepted=("OK", "STALE_SESSION"),
        )
        for _ in range(80):
            result = await self.fixture_read(session, "target_session_status", args)
            if result.get("complete"):
                self.check(
                    result["state"] == "STOPPED", "Fixture session did not stop cleanly"
                )
                return
            await asyncio.sleep(0.1)
        raise TimeoutError("Fixture session did not drain")

    async def exit_fixture(self, session, target, initial=None):
        result = initial or await self.call(
            session, "target_terminate", {"instance": target["instance"]}
        )
        for _ in range(60):
            if result.get("code") == "PROCESS_EXITED":
                self.check(
                    result["instance"] == target["instance"]
                    and result["pid"] == target["pid"],
                    "Exit acknowledged a different fixture process",
                )
                return
            self.check(
                result.get("code") in ("EXIT_PENDING", "EXIT_UNCONFIRMED"),
                "Fixture termination rejected: " + json.dumps(result),
            )
            await asyncio.sleep(0.1)
            result = await self.call(
                session, "target_exit_result", {"instance": target["instance"]}
            )
        raise TimeoutError("Fixture process death was not confirmed")

    async def reload_fixture(self, session, target):
        result = await self.call(
            session,
            "target_framework_reload",
            {
                "instance": target["instance"],
            },
            error=("FAILED",),
        )
        for _ in range(150):
            if result["code"] != "PENDING":
                return result
            await asyncio.sleep(0.1)
            result = await self.call(
                session,
                "target_framework_reload_result",
                {
                    "requestId": result["request"],
                },
                error=("FAILED",),
            )
        raise TimeoutError("Fixture framework reload did not finish")

    async def exercise_framework(self, session):
        pkg = PACKAGE + ".secondary"
        inventory = await self.call(session, "target_list")
        scope = inventory["framework"]["scope"]
        self.check(pkg in scope, "Authorized target scope missing")
        if "android" not in scope:
            denied = await self.call(
                session,
                "target_debug_processes",
                {"package": "android", "enabled": False},
                error=True,
            )
            self.check(
                denied["error"] == "invalid_arguments"
                and "LSP scope" in denied["message"],
                "Non-fixture target was not checked against LSP scope",
            )
        for name, arguments in (
            ("target_scope_request", {"package": "invalid/package"}),
            ("target_scope_remove", {"package": "invalid/package"}),
            ("target_debug_processes", {"package": "invalid/package", "enabled": True}),
            ("target_trace_start", {"package": "invalid/package"}),
            ("target_terminate", {"instance": str(uuid.uuid4())}),
            ("target_scope_result", {"requestId": str(uuid.uuid4())}),
        ):
            await self.call(session, name, arguments, error=True)
        capability = await self.call(
            session, "target_debug_capabilities", error=("UNSUPPORTED",)
        )
        self.check(
            capability["code"] in ("OK", "UNSUPPORTED"),
            "Unknown process extension result",
        )
        if capability["code"] == "UNSUPPORTED":
            result = await self.call(
                session,
                "target_debug_processes",
                {
                    "package": pkg,
                    "enabled": True,
                },
                error=True,
            )
            self.check(
                result["code"] == "UNSUPPORTED",
                "Missing extension was reported as enabled",
            )
        await self.call(session, "fixture_probe", {"operation": "value"})
        target, _ = await self.fixture_target(session)
        result = await self.reload_fixture(session, target)
        self.check(result["code"] == "SUCCEEDED", "Idle Java framework reload failed")
        fresh, _ = await self.fixture_target(session, target["instance"])
        self.check(
            fresh["pid"] == target["pid"], "Java framework reload restarted the process"
        )
        await self.exit_fixture(session, fresh)
        print(
            "Framework: target validation, capabilities, Java reload PASS; root collector not exercised",
            flush=True,
        )

    async def exercise_fixtures(self, session):
        pkg = PACKAGE + ".secondary"
        baseline = "MEOWSCOPE_DEPLOYMENT_TARGETx"
        profiles = await self.call(
            session, "target_startup_list", {"package": "android"}
        )
        self.check(profiles["code"] == "OK", "Non-fixture package was rejected")
        await self.call(
            session, "target_describe", {"instance": str(uuid.uuid4())}, error=True
        )
        for created in self.created:
            language = created["language"]
            source_file = {
                "JAVA": "Main.java",
                "KOTLIN": "Main.kt",
                "C": "native.c",
                "CPP": "native.c",
            }[language]
            source = (ROOT / "scripts/mcp/fixtures" / source_file).read_text()
            document = await self.document(session, created["id"])
            document = await self.save_document(session, document, source)
            job = await self.start_compilation(session, document)
            await self.wait_compilation(session, job, "SUCCEEDED")
            document = await self.document(session, document["id"])
            self.signal("upload:" + document["artifactHash"])
            self.fixture("tracked-upload-" + document["artifactHash"])
            oracle = await self.call(session, "fixture_probe", {"operation": "value"})
            self.check(
                oracle["value"] == baseline, "Fixture baseline was already hooked"
            )
            target, _ = await self.fixture_target(session)
            description = await self.fixture_read(
                session, "target_describe", {"instance": target["instance"]}
            )
            self.check(description["code"] == "OK", "Fixture describe failed")
            current = await self.fixture_read(
                session,
                "target_current",
                {"instance": target["instance"], "id": document["id"]},
            )
            generation = (
                max(current.get("highWater", 0), current.get("generation", 0)) + 1
            )
            inventory = await self.call(session, "target_list")
            active = await self.fixture_submit(
                session,
                "target_deploy",
                {
                    "instance": target["instance"],
                    "id": document["id"],
                    "revision": document["revision"],
                    "generation": generation,
                    "requestId": str(uuid.uuid4()),
                    "deadline": inventory["uptimeMillis"] + 15000,
                },
            )
            self.check(active["state"] == "ACTIVE", "Deployment did not become active")
            if language in ("JAVA", "KOTLIN"):
                oracle = await self.call(
                    session, "fixture_probe", {"operation": "value"}
                )
                self.check(
                    oracle["value"] == "mcp-" + language.lower() + "{" + baseline + "}",
                    "Compiled script did not change the fixture oracle",
                )
                logs = await self.fixture_read(
                    session,
                    "target_logs",
                    {"instance": target["instance"], "limit": 32},
                )
                self.check(
                    "MCP_" + language + "_STARTED" in json.dumps(logs),
                    "Script entry log missing",
                )
                if language == "JAVA":
                    events = await self.fixture_read(
                        session,
                        "target_events",
                        {
                            "instance": target["instance"],
                            "id": document["id"],
                            "sessionId": active["sessionId"],
                            "generation": generation,
                        },
                    )
                    self.check(
                        events["code"] == "OK" and "mcp-observer" in json.dumps(events),
                        "Method observation events missing",
                    )
            else:
                phases = await self.call(
                    session, "fixture_probe", {"operation": "phases"}
                )
                self.check(
                    phases["nativeSourceLoaded"]
                    and phases["nativeSourceLanguage"] == language,
                    "Native self-hook oracle failed",
                )
            if language in ("C", "CPP"):
                reload = await self.reload_fixture(session, target)
                self.check(
                    reload.get("refused"),
                    "Native-resident process allowed framework reload",
                )
            await self.stop_fixture_session(session, document, active, target)
            self.check(
                (await self.call(session, "fixture_probe", {"operation": "value"}))[
                    "value"
                ]
                == baseline,
                "Stop did not restore original fixture method",
            )

            armed = await self.call(
                session,
                "target_startup_publish",
                {
                    "package": pkg,
                    "id": document["id"],
                    "revision": document["revision"],
                    "generation": generation + 1,
                    "stage": "PACKAGE_READY",
                    "endInstance": target["instance"],
                },
            )
            self.check(
                armed.get("startupArmed"),
                "Startup configuration was not published before exit",
            )
            await self.exit_fixture(session, target, armed)
            oracle = await self.call(session, "fixture_probe", {"operation": "value"})
            fresh, _ = await self.fixture_target(session, target["instance"])
            self.check(
                fresh["pid"] != target["pid"], "Fixture process was not restarted"
            )
            for _ in range(80):
                active = await self.fixture_read(
                    session,
                    "target_current",
                    {"instance": fresh["instance"], "id": document["id"]},
                )
                if active.get("state") == "ACTIVE":
                    break
                await asyncio.sleep(0.1)
            self.check(
                active.get("generation") == generation + 1
                and active.get("state") == "ACTIVE",
                "Startup script was not activated",
            )
            if language in ("C", "CPP"):
                phases = await self.call(
                    session, "fixture_probe", {"operation": "phases"}
                )
                self.check(
                    phases["nativeSourceBeforeApplication"]
                    and phases["nativeSourceLanguage"] == language,
                    "Native module was not loaded before Application",
                )
            else:
                self.check(
                    oracle["value"] == "mcp-" + language.lower() + "{" + baseline + "}",
                    "Startup Java/Kotlin hook had no effect",
                )
            profiles = await self.call(session, "target_startup_list", {"package": pkg})
            self.check(profiles["code"] == "OK", "Startup query was not confirmed")
            self.check(
                any(
                    row["scriptId"] == "local." + document["id"]
                    and row["generation"] == generation + 1
                    and row["sha256"] == document["artifactHash"]
                    and row["stage"] == "PACKAGE_READY"
                    for row in profiles["profiles"]
                ),
                "Structured startup profile missing or stale",
            )
            disabled = await self.call(
                session,
                "target_startup_disable",
                {"package": pkg, "id": document["id"]},
            )
            self.check(
                disabled["code"] in ("DISABLED", "DISABLED_STOP_PENDING"),
                "Startup profile was not disabled",
            )
            await self.stop_fixture_session(session, document, active, fresh)
            await self.exit_fixture(session, fresh)
            print(
                f"Fixture {language}: live, stop, startup, process exit PASS",
                flush=True,
            )

    async def exercise(self, url, fixture):
        token = fixture["token"]
        self.check(
            self.wire(url, None).status_code == 401, "Unauthenticated request accepted"
        )
        self.check(self.wire(url, "invalid").status_code == 401, "Wrong token accepted")
        for method in ("GET", "DELETE"):
            self.check(
                self.wire(url, token, method).status_code == 405,
                "Unexpected stateless transport method",
            )
        self.check(
            self.wire(
                url, token, headers={"Origin": "https://untrusted.invalid"}
            ).status_code
            == 403,
            "Unexpected origin accepted",
        )
        self.check(
            self.wire(url, token, headers={"Host": "untrusted.invalid"}).status_code
            == 403,
            "Unexpected host accepted",
        )
        async with httpx2.AsyncClient(
            headers={"Authorization": "Bearer " + token}, timeout=15, trust_env=False
        ) as http:
            async with Client(
                streamable_http_client(url, http_client=http),
                mode="2026-07-28",
                cache=None,
                read_timeout_seconds=15,
            ) as client:
                self.check(
                    client.protocol_version == "2026-07-28",
                    "Modern protocol was not selected",
                )
                self.check(
                    {tool.name for tool in (await client.list_tools()).tools} == TOOLS,
                    "Auto-negotiated catalog differs",
                )
                await self.call(client, "meowscope_status")
        async with httpx2.AsyncClient(
            headers={"Authorization": "Bearer " + token}, timeout=15, trust_env=False
        ) as http:
            async with streamable_http_client(url, http_client=http) as streams:
                async with ClientSession(
                    streams[0], streams[1], read_timeout_seconds=15
                ) as session:
                    initialized = await session.initialize()
                    self.check(
                        initialized.server_info.name == "meowscope",
                        "Wrong MCP server identity",
                    )
                    catalog = await session.list_tools()
                    self.check(
                        {tool.name for tool in catalog.tools} == TOOLS,
                        "Unexpected tool catalog",
                    )
                    for tool in catalog.tools:
                        schema = tool.model_dump(by_alias=True)
                        self.check(
                            schema["annotations"]["readOnlyHint"]
                            == (tool.name in READ_TOOLS),
                            "Incorrect tool annotation",
                        )
                    status = await self.call(session, "meowscope_status")
                    self.check(
                        not status["readOnly"] and status["mode"] == "stateless",
                        "Incorrect status",
                    )
                    self.check(
                        "token" not in status, "Status exposed access credentials"
                    )
                    resources = await session.list_resources()
                    self.check(
                        {str(resource.uri) for resource in resources.resources}
                        == {"meowscope://status", "meowscope://documents"},
                        "Unexpected resource catalog",
                    )
                    for uri in ("meowscope://status", "meowscope://documents"):
                        resource = await session.read_resource(uri)
                        self.check(
                            isinstance(json.loads(resource.contents[0].text), dict),
                            "Invalid resource content",
                        )
                    documents = []
                    cursor = None
                    for _ in range(100):
                        arguments = {"limit": 2}
                        if cursor:
                            arguments["afterId"] = cursor
                        page = await self.call(session, "documents_list", arguments)
                        self.check(
                            len(page["documents"]) <= 2, "Document page exceeded limit"
                        )
                        documents.extend(page["documents"])
                        cursor = page.get("nextCursor")
                        if not cursor:
                            break
                    self.check(cursor is None, "Document pagination did not finish")
                    ids = [doc["id"] for doc in documents]
                    self.check(
                        len(ids) == len(set(ids)), "Duplicate documents across pages"
                    )
                    self.check(
                        set(fixture["documents"]).issubset(ids),
                        "Fixture documents missing",
                    )
                    languages = {
                        doc["language"]
                        for doc in documents
                        if doc["id"] in fixture["documents"]
                    }
                    self.check(
                        len(languages) == 4, "Four document languages not represented"
                    )
                    first_id = fixture["documents"][0]
                    content = ""
                    offset = 0
                    revision = None
                    for _ in range(100):
                        arguments = {"id": first_id, "offset": offset, "limit": 9}
                        if revision:
                            arguments["revision"] = revision
                        page = await self.call(session, "document_read", arguments)
                        content += page["text"]
                        revision = page["revision"]
                        if page["complete"]:
                            break
                        self.check(
                            page["nextOffset"] > offset, "Non-advancing content cursor"
                        )
                        offset = page["nextOffset"]
                    self.check(
                        content == fixture["source"],
                        "Unicode source pagination changed content",
                    )
                    self.check(
                        revision == hashlib.sha256(content.encode()).hexdigest(),
                        "Wrong content revision",
                    )
                    diagnostic = await self.call(
                        session,
                        "document_read",
                        {"id": first_id, "field": "diagnostics"},
                    )
                    self.check(
                        json.loads(diagnostic["text"]) == [],
                        "Unexpected fixture diagnostics",
                    )
                    for name, arguments in (
                        ("meowscope_status", {"unexpected": True}),
                        ("documents_list", {"limit": 0}),
                        ("documents_list", {"limit": "2"}),
                        ("document_read", {"id": "../outside"}),
                        ("document_read", {"id": first_id, "offset": 1}),
                        ("document_read", {"id": first_id, "limit": 4097}),
                        ("document_read", {"id": first_id, "field": "invalid"}),
                    ):
                        await self.call(session, name, arguments, error=True)
                    missing = await self.call(
                        session, "document_read", {"id": str(uuid.uuid4())}, error=True
                    )
                    self.check(
                        missing["error"] == "document_not_found",
                        "Missing document reported incorrectly",
                    )
                    self.signal("edit")
                    self.fixture("edited")
                    await self.call(
                        session,
                        "document_read",
                        {"id": first_id, "offset": 1, "revision": revision},
                        error=True,
                    )
                    editing = fixture["documents"][0]
                    self.signal("open-editor:" + editing)
                    self.fixture("editor-open")
                    document = await self.document(session, editing)
                    old = (await self.call(session, "document_read", {"id": editing}))[
                        "text"
                    ]
                    await self.save_document(
                        session, document, old + "\n// MCP concurrent change\n"
                    )
                    self.signal("verify-editor")
                    self.fixture("editor-verified")
                    restart_job = await self.exercise_compiler(session)
                    await self.exercise_attachments(session)

        body = {
            "jsonrpc": "2.0",
            "id": 10,
            "method": "tools/call",
            "params": {"name": "meowscope_status", "arguments": {}},
        }
        with ThreadPoolExecutor(max_workers=4) as pool:
            replies = list(
                pool.map(lambda _: self.wire(url, token, body=body), range(12))
            )
        for reply in replies:
            self.check(
                reply.status_code == 200 and not reply.json()["result"].get("isError"),
                "Concurrent call failed",
            )

        self.signal("restart")
        restarted = self.fixture("restarted")
        self.check(
            self.wire(url, token, body=body).status_code == 401,
            "Revoked token still accepted",
        )
        async with httpx2.AsyncClient(
            headers={"Authorization": "Bearer " + restarted["token"]},
            timeout=15,
            trust_env=False,
        ) as http:
            async with streamable_http_client(url, http_client=http) as streams:
                async with ClientSession(
                    streams[0], streams[1], read_timeout_seconds=15
                ) as session:
                    await session.initialize()
                    await self.call(session, "meowscope_status")
                    await self.wait_compilation(session, restart_job, "SUCCEEDED")
                    await self.call(
                        session,
                        "artifact_upload_status",
                        {"uploadId": self.restart_upload},
                        error=True,
                    )
                    if self.args.fixtures:
                        await self.exercise_fixtures(session)
                        await self.exercise_bundle(session)
                        await self.exercise_framework(session)
                    for created in self.created:
                        document = await self.document(session, created["id"])
                        deleted = await self.call(
                            session,
                            "document_delete",
                            {
                                "id": document["id"],
                                "editRevision": document["editRevision"],
                            },
                        )
                        self.check(
                            deleted["deleted"]
                            and deleted["deploymentRecordsRetained"]
                            == self.args.fixtures,
                            "Unexpected deletion result",
                        )
                        missing = await self.call(
                            session, "document_read", {"id": document["id"]}, error=True
                        )
                        self.check(
                            missing["error"] == "document_not_found",
                            "Deleted document remained readable",
                        )
                    records = []
                    after = {}
                    while True:
                        page = await self.call(
                            session, "deleted_deployments", {**after, "limit": 2}
                        )
                        records.extend(row["id"] for row in page["records"])
                        if "nextCursor" not in page:
                            break
                        after = {"afterId": page["nextCursor"]}
                    for created in self.created:
                        self.check(
                            (created["id"] in records) == self.args.fixtures,
                            "Deleted deployment record discovery mismatch",
                        )

    def run(self):
        services = self.command(
            "shell", "dumpsys", "activity", "services", PACKAGE
        ).stdout
        self.check(
            ".mcp.McpService" not in services,
            "Stop the existing MCP service before this acceptance run",
        )
        if not self.args.skip_install:
            abi = self.command("shell", "getprop", "ro.product.cpu.abi").stdout.strip()
            flavor = {"arm64-v8a": "arm64", "armeabi-v7a": "arm32", "x86_64": "x64", "x86": "x86"}[abi]
            for apk in (
                f"native-compiler-plugin/build/outputs/apk/{flavor}/debug/native-compiler-plugin-{flavor}-debug.apk",
                "app/build/outputs/apk/debug/app-debug.apk",
                "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
            ):
                self.command("install", "-r", str(ROOT / apk))
        paths = self.command("shell", "pm", "path", PACKAGE).stdout.strip().splitlines()
        self.check(
            len(paths) == 1 and paths[0].startswith("package:"),
            "Expected one installed controller APK",
        )
        installed_digest = self.command(
            "shell", "sha256sum", paths[0][8:]
        ).stdout.split()[0]
        self.check(
            len(installed_digest) == 64
            and all(c in "0123456789abcdef" for c in installed_digest),
            "Installed APK hash unavailable",
        )
        if self.args.fixtures:
            self.setup_fixtures()
        if self.args.root_receipts:
            self.command(
                "shell", "su", "-c", "test -d /data/user/0/" + PACKAGE + "/cache"
            )
        else:
            self.command("shell", "run-as", PACKAGE, "pwd")
        self.command("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        self.command("shell", "wm", "dismiss-keyguard")
        # Foreground the public launcher before instrumentation; some OEMs deny background UI starts.
        self.command(
            "shell",
            "am",
            "start",
            "-W",
            "-n",
            PACKAGE + "/.editor.ScriptLibraryActivity",
        )
        self.process = subprocess.Popen(
            [
                *self.adb,
                "shell",
                "-n",
                "-x",
                shlex.join(
                    (
                        "am",
                        "instrument",
                        "-w",
                        "-r",
                        "-e",
                        "phase",
                        "mcp",
                        "-e",
                        "mcpRun",
                        self.run_id,
                        "-e",
                        "mcpFixtures",
                        str(self.args.fixtures).lower(),
                        PACKAGE
                        + ".test/"
                        + PACKAGE
                        + ".control.ControlInstrumentation",
                    )
                ),
            ],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            stdin=subprocess.DEVNULL,
            text=True,
        )
        try:
            fixture = self.fixture("ready")
            if self.args.host:
                url = f"http://{self.args.host}:{fixture['port']}/mcp"
            else:
                self.forward = self.command(
                    "forward", "tcp:0", "tcp:" + str(fixture["port"])
                ).stdout.strip()
                self.check(self.forward.isdigit(), "ADB did not allocate a local port")
                url = "http://127.0.0.1:" + self.forward + "/mcp"
            asyncio.run(self.exercise(url, fixture))
        finally:
            unfinished = True
            try:
                if self.process.poll() is None:
                    self.signal("finish", check=False)
                output = self.process.communicate(timeout=40)[0]
                unfinished = False
                if output and "MCP PASS" not in output:
                    print(output, file=sys.stderr)
            finally:
                if self.process.poll() is None:
                    self.process.terminate()
                    try:
                        self.process.communicate(timeout=5)
                    except subprocess.TimeoutExpired:
                        self.process.kill()
                        self.process.communicate()
                if self.forward:
                    self.command(
                        "forward", "--remove", "tcp:" + self.forward, check=False
                    )
                self.cleanup(force=unfinished)
                self.restore_fixtures()
        self.check(
            self.process.returncode == 0 and "MCP PASS" in output,
            "Device acceptance failed: " + output,
        )
        report = {
            "serial": self.args.serial,
            "hostChecks": self.checks,
            "deviceResult": output.strip(),
            "pythonMcp": "2.3.0",
            "serverMcp": "0.17.0",
            "ktor": "3.6.1",
            "debugApkSha256": installed_digest,
            "connection": "direct" if self.args.host else "adb-forward",
            "host": str(self.args.host) if self.args.host else "127.0.0.1",
            "fixtures": self.args.fixtures,
        }
        directory = ROOT / "build/reports/mcp"
        directory.mkdir(parents=True, exist_ok=True)
        destination = directory / (self.args.serial.replace(":", "_") + ".json")
        destination.write_text(json.dumps(report, indent=2) + "\n")
        print(
            f"MCP PASS serial={self.args.serial} hostChecks={self.checks} report={destination}"
        )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--skip-install", action="store_true")
    parser.add_argument(
        "--fixtures",
        action="store_true",
        help="Exercise only the signed project fixture apps through MCP; temporarily configures their LSP scope",
    )
    parser.add_argument("--lsp-cli", default="/data/adb/modules/zygisk_vector/cli")
    parser.add_argument(
        "--host",
        type=ipaddress.IPv4Address,
        help="Connect directly to this device IPv4 address instead of using an ADB forward",
    )
    parser.add_argument(
        "--root-receipts",
        action="store_true",
        help="Use already authorized su for this test's private coordination files when run-as is disabled",
    )
    acceptance = Acceptance(parser.parse_args())
    try:
        acceptance.run()
    finally:
        acceptance.restore_fixtures()

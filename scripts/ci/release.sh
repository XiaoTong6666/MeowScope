#!/usr/bin/env bash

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

set -euo pipefail

version_code=$(git rev-list --count HEAD)
commit=$(git rev-parse HEAD)
tag="v${version_code}"
title="MeowScope 1.${version_code} (Nightly)"
assets=(
  "MeowScope_v${version_code}.apk"
  "MeowScope_Clang_arm64-v8a_v${version_code}.apk"
  "MeowScope_Clang_armeabi-v7a_v${version_code}.apk"
  "MeowScope_Clang_x86_64_v${version_code}.apk"
  "MeowScope_Clang_x86_v${version_code}.apk"
)
for asset in "${assets[@]}"; do
  test -s "dist/$asset" || { echo "Missing release APK: $asset" >&2; exit 1; }
done
test "$(find dist -name '*.certificate' | wc -l)" -eq "${#assets[@]}" || { echo 'Expected one signing certificate per APK' >&2; exit 1; }
test "$(cat dist/*.certificate | sort -u | wc -l)" -eq 1 || { echo 'APK signing certificates differ; refusing release' >&2; exit 1; }
(
  cd dist
  sha256sum "${assets[@]}" > SHA256SUMS
)
cat > dist/release-notes.md <<EOF
Nightly build from ${commit}. Version: 1.${version_code}.

Install MeowScope_v${version_code}.apk on supported devices. Java and Kotlin compilation are included.

For C/C++ compilation, download the Clang plugin matching your device (arm64-v8a, armeabi-v7a, x86_64 or x86), install the APK with the Android system installer, and return to MeowScope. It is detected automatically; no in-app import is needed. The plugin is optional for precompiled native libraries.

All APKs use the project's Android debug signing key. Checksums are in SHA256SUMS.
EOF
{
  printf '\n## Message\n\n```text\n'
  git log -1 --pretty=%B
  printf '```\n'
} >> dist/release-notes.md

# Refuse to repoint a tag or partially replace an already published release.
if git rev-parse --verify "refs/tags/$tag" >/dev/null 2>&1; then
  test "$(git rev-parse "$tag^{commit}")" = "$commit"
fi
if gh release view "$tag" --json isDraft,targetCommitish > dist/release.json 2>/dev/null; then
  if test "$(jq -r .isDraft dist/release.json)" = false; then
    mkdir -p dist/published
    gh release download "$tag" --pattern SHA256SUMS --dir dist/published
    cmp dist/SHA256SUMS dist/published/SHA256SUMS
    gh release edit "$tag" --title "$title" --prerelease=false --notes-file dist/release-notes.md
    exit 0
  fi
  test "$(jq -r .targetCommitish dist/release.json)" = "$commit"
else
  gh release create "$tag" --target "$commit" --draft --prerelease=false --title "$title" --notes-file dist/release-notes.md
fi
gh release upload "$tag" "${assets[@]/#/dist/}" dist/SHA256SUMS --clobber
gh release edit "$tag" --draft=false --prerelease=false --title "$title" --notes-file dist/release-notes.md

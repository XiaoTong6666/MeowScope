#!/usr/bin/env python3
"""Apply the reviewed, pinned LSP patches without resetting any local changes."""
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]

def git(repository, *args, check=True):
    return subprocess.run(["git", "-C", str(repository), *args], check=check, capture_output=True, text=True)

for relative, commit, patch in [
    ("third_party/lsp-runtime/external/dobby", "05a09ac6807a6bb1726350e40ea4b127c1c79809", "lsp-dobby-patch-failure.patch"),
    ("third_party/lsp-runtime/external/lsplant", "2d22a122fbd061b57501c678908d57f2616b5e0d", "lsp-native-jni-backup.patch"),
    ("third_party/lsp-runtime", "7afa2b83a37c53403fb06b95045e5875344dd52c", "lsp-native-extensions.patch"),
]:
    repository = ROOT / relative
    if git(repository, "rev-parse", "HEAD").stdout.strip() != commit:
        raise SystemExit(f"Unexpected revision in {relative}; no patch applied there")
    patch_file = str(ROOT / "third_party/patches" / patch)
    if git(repository, "apply", "--reverse", "--check", patch_file, check=False).returncode == 0:
        print(f"Already applied: {patch}")
        continue
    git(repository, "apply", "--check", patch_file)
    git(repository, "apply", patch_file)
    print(f"Applied: {patch}")

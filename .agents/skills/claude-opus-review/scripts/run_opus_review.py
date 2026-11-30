#!/usr/bin/env python3
"""Bundle selected files / git diff and invoke local Claude Code CLI (Opus) in single-turn mode."""

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

SECRET_NAMES = {".env", ".env.local", "local.properties", "credentials.json", "id_rsa"}


def find_claude() -> str:
    candidates = [
        shutil.which("claude"),
        str(Path.home() / ".local/bin/claude"),
        "/opt/homebrew/bin/claude",
        "/usr/local/bin/claude",
    ]
    for c in candidates:
        if c and Path(c).is_file() and os.access(c, os.X_OK):
            return c
    raise FileNotFoundError("Claude CLI not found. Install Claude Code and run `claude login`.")


def build_bundle(question: str, files: list[str], include_diff: bool, max_bytes: int) -> str:
    parts = [
        "You are a senior staff engineer providing a blunt, concrete, evidence-based review.",
        "Cite exact filenames and line numbers. Explicitly mark anything you cannot verify from the provided files.",
        "",
        "## Review Request",
        question.strip(),
        "",
    ]
    used = sum(len(p.encode("utf-8")) for p in parts)

    if include_diff:
        diff = subprocess.run(["git", "diff", "HEAD"], capture_output=True, text=True).stdout
        if diff.strip():
            block = f"\n===== GIT DIFF (HEAD) =====\n{diff}\n"
            b_len = len(block.encode("utf-8"))
            if used + b_len <= max_bytes:
                parts.append(block)
                used += b_len

    for raw_path in files:
        p = Path(raw_path)
        if not p.is_file():
            print(f"[skip] not found: {raw_path}", file=sys.stderr)
            continue
        if p.name in SECRET_NAMES:
            print(f"[skip] secret file excluded: {raw_path}", file=sys.stderr)
            continue
        text = p.read_text(encoding="utf-8", errors="ignore")
        numbered = "\n".join(f"{i}: {line}" for i, line in enumerate(text.splitlines(), 1))
        block = f"\n===== FILE: {raw_path} =====\n{numbered}\n"
        b_len = len(block.encode("utf-8"))
        if used + b_len > max_bytes:
            remaining = max_bytes - used
            if remaining > 2000:
                parts.append(block[:remaining] + "\n...[truncated due to --max-bytes]...\n")
            print(f"[warn] reached --max-bytes ({max_bytes}); stopping at {raw_path}", file=sys.stderr)
            break
        parts.append(block)
        used += b_len

    return "\n".join(parts)


def main() -> int:
    ap = argparse.ArgumentParser(description="Run a single-turn Claude Opus review on bundled files.")
    ap.add_argument("-q", "--question", required=True, help="Review prompt / focus areas")
    ap.add_argument("-f", "--files", nargs="*", default=[], help="Source/log files to include")
    ap.add_argument("--diff", action="store_true", help="Include `git diff HEAD`")
    ap.add_argument("--model", default="opus", help="Claude model (default: opus)")
    ap.add_argument("--max-bytes", type=int, default=180_000, help="Max UTF-8 bundle size")
    ap.add_argument("-o", "--out", help="Optional file path to save the response")
    args = ap.parse_args()

    claude_bin = find_claude()
    bundle = build_bundle(args.question, args.files, args.diff, args.max_bytes)
    print(f"Sending {len(bundle.encode('utf-8'))} bytes to {claude_bin} (--model {args.model})...", file=sys.stderr)

    proc = subprocess.run(
        [claude_bin, "-p", "--model", args.model, "--tools", "", "--no-session-persistence"],
        input=bundle,
        text=True,
        capture_output=True,
    )
    if proc.returncode != 0:
        print(proc.stderr or proc.stdout, file=sys.stderr)
        return proc.returncode

    if args.out:
        Path(args.out).write_text(proc.stdout, encoding="utf-8")
        print(f"Saved review to {args.out}", file=sys.stderr)
    print(proc.stdout)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

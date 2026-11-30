---
name: claude-opus-review
description: Consults the locally installed Claude Code CLI (`claude --model opus`) for an independent second-opinion architecture, code, UI/UX, or test-result review using a single-turn bundled prompt that avoids tool-permission hangs. Use when the user asks to consult Claude/Opus, get a second opinion from Claude Opus, cross-check multi-agent findings with Claude, or review code/UI/test logs with their Claude account.
---

# Claude Opus Second-Opinion Review

Runs the globally installed Claude Code CLI (`claude -p --model opus --tools "" --no-session-persistence`) on a curated bundle of source files, git diffs, and test logs to get an independent, high-signal review without interactive permission hangs.

## Prerequisites

- Local Claude Code CLI authenticated via `claude login` (typically `~/.local/bin/claude` or on `PATH`).
- Needs network + `~/.claude` access when invoked via terminal command.

## Workflow

1. **Select focused context** (aim for 20–150 KB total):
   - Core source files relevant to the question (or `git diff`)
   - Test/benchmark logs if evaluating runtime behavior or model quality
   - Never include secrets, `.env`, `local.properties`, or binary files
2. **Run the bundled single-turn Opus review** via `scripts/run_opus_review.py`:
   ```bash
   python3 scripts/run_opus_review.py \
     --question "Review UI/UX, local LLM benchmark results, and P0 stability risks." \
     --files app/src/main/java/.../Coach.kt app/src/main/java/.../CollectScreen.kt \
     --out /tmp/opus_review.md
   ```
3. **Cross-verify Opus findings against the real codebase**:
   - Any item Opus marks as unverified (from omitted files) MUST be checked in the actual source before reporting to the user so false positives are filtered out.
4. **Synthesize** with any parallel subagent reviews into a prioritized P0 / P1 / P2 action plan.

## Why Single-Turn (`--tools ""`)?

Running `claude -p` with interactive tool permissions (`--permission-mode plan` or `--allowedTools`) can stall or wait silently for several minutes in non-interactive shells. Bundling the relevant files directly into stdin with `--tools "" --no-session-persistence` avoids tool-loop stalls, preserves the user's session cleanliness, and yields deep Opus reasoning in one shot.

## Options in `scripts/run_opus_review.py`

- `--question` / `-q`: Review prompt or focus areas (required).
- `--files` / `-f`: Explicit file paths to include in the bundle.
- `--diff`: Include `git diff` (staged + unstaged) from the current repo.
- `--model`: Claude model alias (default: `opus`).
- `--max-bytes`: Bundle byte budget (default: `180000`).
- `--out` / `-o`: Optional path to save Opus's markdown response.

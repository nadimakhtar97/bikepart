# Product Camera Recovery Implementation Plan

> **For agentic workers:** Execute test-first in an isolated develop worktree.

**Goal:** Recover an in-progress product form after external camera kills the BikePart process.
**Architecture:** Versioned app-private atomic journal before external launch; authorized navigation restores explicit form state and offers confirmation of an orphaned capture.
**Tech Stack:** Compose, Android AtomicFile, existing FileProvider and product draft model.
**Spec:** docs/superpowers/specs/2026-12-27-camera-draft-recovery-design.md

## Global Constraints
No remote/schema changes, no authorization expansion, no automatic save, no physical or hosted testing. Exact workspace and role, bounded journal, backup exclusion.

## Tasks
- [x] Add regression for durable disk handoff, expiry/workspace mismatch, canceled and accepted capture; build and test.
- [x] Implement journal serialization/atomic persistence; bind to capture launch and callback.
- [x] Restore route/form after verified Ready state, provide explicit decision for unknown capture, reject stale/foreign grant; remove journal on explicit discard or save submission.
- [x] Test actual process break on disposable emulator where practical; run focused regression, existing workspace tests, JVM, Android build/lint and CI. Document limitations.

**Pending rollout:** Reproduce actual low-memory process death during the vendor camera on Connected Staging and confirm recovery. Do not treat the deterministic cold-start harness as a physical-device LMK measurement.

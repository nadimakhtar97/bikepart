# Sprocket B launcher icon implementation plan

> **For agentic workers:** Use superpowers:executing-plans for the sequential steps.

**Goal:** Replace the default Android robot with the selected Sprocket B.
**Architecture:** Keep the original SVG as editable source; convert exact paths
into Android adaptive foreground, background and monochrome VectorDrawables.
Export equivalent fallback density WebPs and Play Store PNG separately.
**Tech Stack:** Android XML vector resources, SVG, WebP/PNG, Android instrumented tests.
**Spec:** [Approved design](../specs/2026-12-30-sprocket-b-icon-design.md).

## Global constraints
108dp layers, existing package/manifest references, no runtime logic/dependency,
no merge/deployment. Test synthetic Debug only, verify Staging compilation with
its synthetic offline fixture if available, not real connected Staging or release.

## Tasks
- [x] Add instrumented `LauncherIconTest` that loads both packaged adaptive aliases,
  verifies the approved background and foreground positions, transparency of the
  monochrome silhouette and actual rendered mask. Reproduce RED on old resources.
- [x] Convert approved SVG paths directly, set explicit monochrome layer for both
  aliases, render matching density WebPs and 512px square store export.
- [x] Run Debug APK, test APK, JVM tests, lint; rerun launcher tests and capture
  production-sized output using the Android drawable renderer, plus emulator
  launcher screenshot. Verify exact master path geometry and fallback file sizes.
- [x] Review and document what passed, genuine limits, and artifacts.
- [ ] Open one PR to develop; provide source and store asset. No publication or merge.

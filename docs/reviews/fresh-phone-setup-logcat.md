# Collect one safe setup failure line

Added Debug Logcat filters for macOS/Linux and PowerShell. Verified fixed vocabulary in [SetupStage](../../app/src/main/java/com/nadim/bikepart/sync/SetupStage.kt) and [SetupTraceTest](../../app/src/test/java/com/nadim/bikepart/sync/SetupTraceTest.kt). The filter is for catalog reads, not proof that setup or primary activation succeeded. No hosted or device test was run for this documentation change.

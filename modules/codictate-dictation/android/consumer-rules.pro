# ONNX Runtime's Java API (ai.onnxruntime, from its AAR's classes.jar): its JNI library finds
# these classes, their fields and methods by name. Its telemetry classes are left out: the
# provider that starts them is never in the app (build.gradle).
-keep class !ai.onnxruntime.telemetry.**,!ai.onnxruntime.TelemetryInitializer,ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

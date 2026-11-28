# HyperNPU — Xiaomi 15T Pro Offline AI Utility

**HyperNPU** (`com.hypernpu.ai`) is an offline-first Android AI utility & smart media curation app engineered for the **Xiaomi 15T Pro (MediaTek Dimensity 9400+ / MT6991, NPU 890, Immortalis-G925 MC12, 12GB LPDDR5X RAM)**.

## Key Features
- **Module A — Smart Gallery Curation (`SmartCurationEngine`)**:
  1. Fast CPU technical filter (3x3 Laplacian blur variance, exposure histograms, screenshot/messaging heuristics).
  2. 60-second semantic burst clustering (>92% cosine similarity), retaining only the sharpest frame per burst.
  3. NPU aesthetic scoring (`NIMA` INT8 via LiteRT) ranking the bottom X% (default 20%).
  4. Safe, reversible deletion via `MediaStore.createTrashRequest()` (30-day Android Trash).
- **Module B — Visual RAG Search (`VisualRagEngine`)**:
  - Local SQLite 512-dim float32 vector store (`hypernpu_vectors.db`) + overnight `WorkManager` indexing (`RequiresCharging` + `RequiresDeviceIdle`).
- **Module C — Zero-Root Device Diagnostics (`DiagnosticsEngine`)**:
  - Real-time `BatteryManager` (mA, mV, °C), `ActivityManager.MemoryInfo`, `PowerManager` thermal status/headroom, `StatFs`, and `ApplicationExitInfo`.
- **Module D — Conversational Orchestrator (`LocalToolRegistry`)**:
  - Offline JSON tool-calling assistant with hot-swappable `models_manifest.json` and bilingual English/Hebrew support.

## Build Locally
```bash
./gradlew testDebugUnitTest assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

Optional C++ `llama.cpp` Vulkan JNI build (requires NDK + CMake):
```bash
./gradlew assembleDebug -PenableLlamaCpp=true
```

## AOT Model Conversion
See `/scripts/aot_pipeline/convert_models.py` and `/scripts/aot_pipeline/Dockerfile` to generate INT8 `.tflite` models for MediaTek NPU 890.

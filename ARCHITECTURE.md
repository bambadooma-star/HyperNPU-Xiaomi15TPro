# HyperNPU Architecture

## 1. Hybrid Compute Routing
- **Vision (CNN/ViT)**: Routed to **MediaTek NPU 890** via Google LiteRT (`com.google.ai.edge.litert:litert:2.4.1` + `litert-npu-runtime-mediatek:2.4.1`) with automatic `Accelerator.NPU -> Accelerator.GPU -> Accelerator.CPU` fallback.
- **LLMs**: Routed to **Immortalis-G925 GPU** via `com.google.ai.edge.litertlm:litertlm-android:0.20.0` (`.litertlm`), with an optional C++ JNI bridge (`LlamaCppBridge`) for `.gguf` models.

## 2. Dynamic Resource & Thermal Governance (`ResourceArbiter`)
- Uses a `Mutex` to enforce strict mutual exclusion between `VISION_NPU` and `LLM_ENGINE`.
- Blocks LLM loading if `availMem < 2200 MB` or `lowMemory == true`.
- Reduces batch size on `THERMAL_STATUS_MODERATE` and pauses heavy inference on `THERMAL_STATUS_SEVERE`+.
- Automatically unloads models after 60 seconds of inactivity.

## 3. Hot-Swappable Model Manifest (`models_manifest.json`)
- Model binaries are decoupled from the APK and stored in `getExternalFilesDir("models")`.
- Supports sideloading via Android Storage Access Framework (`OpenDocument`) or direct download with SHA-256 verification.

## 4. Quantized Multilingual Guardrail
- Small INT4 LLMs (2B–4B) are prompted to reason in English only and emit strict JSON tool calls (`curate_gallery`, `search_gallery`, `run_diagnostics`, `model_status`), while Hebrew responses use concise deterministic templates.

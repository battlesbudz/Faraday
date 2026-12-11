# LiteRT-LM 0.20.1 reviewed source delta

Upstream: https://github.com/google-ai-edge/LiteRT-LM

- SDK commit: `e88157cd09316fbc8d55956c9e46a05c61c31f42`
- LiteRT dependency: `28e1e805d5abc7ecd1951f8cf0fbde739cd6f709`
- Source patch and every changed file SHA256: `reviewed-source.json`
- Upstream license: `LICENSE` (Apache 2.0)

`PATCH.diff` contains the frozen runtime projected-audio path, native PCM owner, normal owner JNI binding, observational timing, checked Session/Conversation lifecycle changes, and focused source regression tests. It contains no model weights, materialized Git-LFS objects, host binaries, compiled classes, or research scratch logs.

Apply only to the exact upstream commit. The source manifest validates every resulting changed file before compilation. The producer applies two checked transformations after source verification: API30 on the reviewed Android NDK repository declaration, and Android-only static linking for the normal native-owner JNI target.

0.20.1 provides only `libGemmaModelConstraintProvider.so` and `libwebgpu_dawn.so` as Android arm64 prebuilts. TopK sampler shared libraries are built from `//runtime/components:top_k_opencl_sampler_so` and `//runtime/components:top_k_webgpu_sampler_so`. Their dynamic runtime C API targets (`top_k_opencl_sampler_runtimecapi` and `top_k_webgpu_sampler_runtimecapi`) require `libLiteRt.so` and depend on `litert_runtime_builtin_none`, so the runtime library owns `kLiteRtRuntimeBuiltin`. With dynamic runtime linking, `//runtime/executor:default_gpu_accelerator` selects the pinned LiteRT target `ml_drift_cl_gl_accelerator_so` on Android, which produces `libLiteRtClGlAccelerator.so`. This replaces the obsolete generic `libLiteRtGpuAccelerator.so` expectation used by older packaging guidance. Package the ClGl output as the explicit Android GPU root and `libLiteRt.so` as the sampler runtime-provider root; retain other linked runtime libraries through the verified `DT_NEEDED` closure. The similarly named WebGPU accelerator is a separate target and does not replace the Android ClGl accelerator. Audit every selected runtime library for 16 KB page compatibility.

The official AAR license and third-party notices are retained. This candidate is not proof of Android execution, GPU initialization, trained-model quality, or physical audio.

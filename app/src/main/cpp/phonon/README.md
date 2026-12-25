# libphonon Android bridge

`Phonon_jni.cpp` dynamically loads the official libphonon 1.1.0 Android ARM64
package from the installed `nativeLibraryDir`. It checks Linux
`getauxval(AT_HWCAP) & HWCAP_ASIMDDP` before loading either runtime: dotprod
uses `libphonon.so`; otherwise it uses `libphonon-base.so`. Do not load both.
The model keeps a shared native owner while each utterance owns its stream;
destroying a model is therefore delayed until all native stream handles are
released.

Vendored inputs came from
`libphonon-1.1.0-android-arm64-v8a` (package archive SHA-256
`6362307831a36ae8726fb22c8be6dcea90c6ab298bf44603b5aefc42012be29f`). The
official header is `phonon.h`; the vendored header is the ABI source of truth.
Upstream notices and the model attribution are retained in app assets under
`assets/licenses/phonon/`.

The library load segments have 16 KB (`0x4000`) alignment. Gradle keeps both
vendor objects' symbols so a packaging strip does not rewrite them. The CMake
JNI target is also linked with 16 KB maximum/common page sizes. The release
APK native alignment audit and runtime load still need to pass for a shipped
build.

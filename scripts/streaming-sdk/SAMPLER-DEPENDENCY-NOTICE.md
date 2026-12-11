# Android sampler dependency derivation

LiteRT-LM 0.20.1 no longer ships the OpenCL and WebGPU TopK samplers as Android
arm64 prebuilts. The producer builds `libLiteRtTopKOpenClSampler.so` and
`libLiteRtTopKWebGpuSampler.so` from the pinned source targets. Those outputs import
`kLiteRtRuntimeBuiltin` without declaring the library that provides it. The
0.20.1 source BUILD file marks each dynamic TopK sampler runtime C API module as
requiring the shared LiteRT runtime `libLiteRt.so` and adds
`litert_runtime_builtin_none` so the sampler does not define a private copy of
the table. The `libLiteRt.so` runtime is therefore the sampler's provider; the
JNI library is not the owner of this LiteRT runtime object. The package recipe
adds `libLiteRt.so` as `DT_NEEDED`, retains it as an explicit runtime root, and
checks that its dynamic symbol table exports `kLiteRtRuntimeBuiltin` as an
`OBJECT GLOBAL DEFAULT` definition. Build 1135's actual native-load gate failed
on all five Android profiles, including API 30 and the 16 KB profile. This is
also described in the upstream report
<https://github.com/google-ai-edge/LiteRT-LM/issues/3000>.

The package recipe verifies exact input identities, then derives fresh copies with
an explicit `DT_NEEDED` entry for `libLiteRt.so`. The OpenCL input is reviewed
0.20.1 source-built evidence from producer CI run 48728498204:
SHA-256 `368c24fff8a67fa7e0f2f824c7d6d046774ae878fe4e077c5915d695387a1d82`,
16,880,104 bytes. The verifier fingerprints both sampler inputs and reports both
derived output identities in one fail-closed diagnostic if any pin differs. The reviewed
derived outputs from producer CI run 48777115503 are OpenCL SHA-256
`f2314408837ac46c76c1dbe55e0bc6569668449b131dc84a06d82c6d6f690085`,
17,753,529 bytes, and WebGPU SHA-256
`74259812a8afa596c793701eaeaef5d891a2fbf17837e1df9a8616249ff19002`,
17,629,737 bytes. Both output hashes and byte sizes are pinned. The original
files remain untouched. No sampler
instructions, constant data, symbol ABI or relocation contents change. This
explicit plugin-to-JNI dependency is a narrow packaging compatibility measure;
it does not introduce a process-global runtime or change the SDK/model version.

The WebGPU source-built input identity was refreshed from reviewed 0.20.1 evidence
in producer CI run 48734395923: SHA-256
`09877d9dba250812fbd23781f18ae4b024878653575966ef3fcd751552220b36`,
16,766,912 bytes. The verifier checks Android APS2 packed relocations, plain ELF64
`SHT_RELA` entries, and ELF64 `SHT_RELR` address/bitmap entries. Each decoded RELR
target is verified as `R_AARCH64_RELATIVE` (1027).

The reviewed AArch64 dynamic relocation set is `NONE` (0), `ABS64` (257),
`GLOB_DAT` (1025), `JUMP_SLOT` (1026), `RELATIVE` (1027), `TLS_DTPMOD64`
(1028), `TLS_DTPREL64` (1029), `TLS_TPREL64` (1030), `TLSDESC` (1031), and
`IRELATIVE` (1032). `COPY` (1024) remains forbidden because its write size is
symbol dependent and cannot be bounded by a fixed slot check. The TLS value,
symbol, relative, and IRELATIVE relocations write one 8-byte slot at `r_offset`;
`NONE` writes nothing. `TLSDESC` is the exception to the single-slot shape: the
canonical AArch64 relocation writes a two-word, 16-byte descriptor at
`r_offset`, so the verifier checks the entire 16-byte range. Every nonzero
reviewed relocation's complete write range must fit inside an original writable
`PT_LOAD`. The added metadata `PT_LOAD` is read-only and begins above the end of
all original allocations, so no relocation can target the added metadata; the
same original writable `PT_LOAD` range check enforces that invariant. On an
unreviewed kind, diagnostics include a combined count histogram for all kinds
from both samplers and identify every target-range violation by sampler, kind,
offset, and write width.

PatchELF 0.18.0 is obtained from its official pinned NixOS release, with archive
and executable hashes in `patchelf-tool.json`. It is a GPL-3.0-or-later host build
tool, not an APK/AAR payload. Its license is
<https://github.com/NixOS/patchelf/blob/0.18.0/COPYING>. The generated ELF does not
contain PatchELF code. Existing SDK/prebuilt licenses and notices are retained.

The rewrite moves string/dynamic tables into one new segment. The recipe makes
that metadata-only segment and `PT_DYNAMIC` read-only, preserving every original
LOAD/RELRO range. It verifies the full old string-table prefix, dynamic pointers,
symbols, runtime sections, normal, Android-packed and RELR relocation bytes/targets,
16 KB page separation and absence of executable writable pages/text relocations.
Any unexpected input, tool, layout or output fails the build. No test bypass or
load-order workaround is used. The existing test intentionally encounters the
plugins before the JNI library, exercising the declared dependency on Android.

The APS2 decoder uses the format described by AOSP's
`android-11.0.0_r1/linker/linker_reloc_iterators.h`. AOSP's matching `linker.cpp`
supports read-only dynamic tables and only writes `DT_DEBUG` when writable;
these derived libraries have no `DT_DEBUG`. Source references:

- <https://android.googlesource.com/platform/bionic/+/android-11.0.0_r1/linker/linker_reloc_iterators.h>
- <https://android.googlesource.com/platform/bionic/+/android-11.0.0_r1/linker/linker.cpp>

AOSP reference notice:

Copyright (C) 2015 The Android Open Source Project. All rights reserved.

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

- Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.
- Redistributions in binary form must reproduce the above copyright notice,
  this list of conditions and the following disclaimer in the documentation
  and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE,
EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

# Third-party notices

## Mika floating capsule logic adaptations

`CapsuleDomain.kt`, `CapsuleModel.kt`, `CapsuleCardModel.kt`, `CapsuleDock.kt`,
`DoubleTap.kt`, `CapsuleIdle.kt`,
`CapsulePreview.kt`, `CapsuleVoice.kt`, and `CapsuleInteraction.kt` adapt pure floating-capsule domain,
selection, timing, placement, preview, and routing logic from Mika by Wang Zan
(Apache License 2.0), source revision `2ca391c4c868`:
https://github.com/wangzan101/Mika/tree/2ca391c4c868/app/src/main/java/com/wangzan101/mika/capsule.
Android overlay layout/gesture behavior in `CapsuleOverlayController.kt`, card
view-model additions, dock preferences, and projection timing conventions adapt
Mika's `CapsuleController.kt`, `CapsuleContent.kt`, `CapsuleCardContent.kt`, and
`CapsuleDock.kt`. Faraday's journal and process-state projection, window
management, package names, and English public-facing copy are new or changed;
each adapted file marks those changes in its header. The full license is
included at `app/src/main/assets/licenses/smart-turn/Apache-2.0.txt`; the
upstream LICENSE is at https://github.com/wangzan101/Mika/blob/2ca391c4c868/LICENSE.

## Mika ADB pairing primitives

`AdbEd25519.kt`, `AdbSpake2.kt`, and `AdbPairingAuth.kt` are adaptations of
the corresponding files in Mika by Wang Zan (Apache License 2.0), at
https://github.com/wangzan101/Mika/tree/2ca391c4c868/core/src/main/kotlin/com/wangzan101/mika/core/adb.
The package was changed for Faraday and attribution comments were added. A copy of Apache License
2.0 is included at `app/src/main/assets/licenses/smart-turn/Apache-2.0.txt`;
the upstream LICENSE is at https://github.com/wangzan101/Mika/blob/2ca391c4c868/LICENSE.

`AndroidAdbExecTransport.kt` adapts Mika's ADB connection and packet framing
from `AdbConnection.kt`, `AdbMessage.kt`, and `AdbTls.kt` at the same revision.
The transport protocol is adapted to Faraday's durable identity and helper
launch contract; Mika's Apache-2.0 license applies to the adapted portions.

## Mika shell-helper handoff reference

`PrivilegeHelperMain.kt` adapts the app_process handoff pattern and shell-context
bootstrap from Mika's `HelperProcess.kt` and `ShellContext.kt` (Wang Zan,
Apache License 2.0), referenced at
https://github.com/wangzan101/Mika/tree/2ca391c4c868/app/src/main/java/com/wangzan101/mika/cap/phone/shell.
Faraday's package names and AIDL backend are its own; the handoff protocol is
adapted for the chartered nonce/provider contract. The full license is included
at `app/src/main/assets/licenses/smart-turn/Apache-2.0.txt`.

## Mika pairing front-end adaptations

`PairingScreen.kt` adapts the dialog-text reading rules from Mika's
`core/shell/PairingScreen.kt`. The armed reader, RemoteInput notification
fallback and setup flow in `PairingSetupController.kt`, `PairingCodeReader.kt`
and `PairingNotifier.kt` adapt Mika's
`cap/phone/setup/{PairingCoordinator,PairingCodeReader,PairingNotifier}.kt`
(Wang Zan, Apache License 2.0) at Mika HEAD `2ca391c4c868`:
https://github.com/wangzan101/Mika/tree/2ca391c4c868/core/src/main/kotlin/com/wangzan101/mika/core/shell
and
https://github.com/wangzan101/Mika/tree/2ca391c4c868/app/src/main/java/com/wangzan101/mika/cap/phone/setup.
The full license is included at `app/src/main/assets/licenses/smart-turn/Apache-2.0.txt`;
the upstream LICENSE is at https://github.com/wangzan101/Mika/blob/2ca391c4c868/LICENSE.

## Mika accessibility identity design adaptation

`RecipeNode` identity matching and the recipe FAB selector adapt the design
principles of Mika's `ScreenReader`, `AndroidScreen`, and core `Accuracy`
components (Wang Zan, Apache License 2.0): separating role/name/resource
identity, excluding transient accessibility windows from click candidates,
and failing closed when identity is ambiguous. Faraday's implementation was
written independently and does not copy Mika source code. The upstream
license is available at https://github.com/wangzan101/Mika/blob/2ca391c4c868/LICENSE.
# CAM++ speaker-verification model

The CAM++ speaker-verification model is from the 3D-Speaker project (Alibaba
DAMO Academy), licensed under Apache-2.0. Source model: ModelScope
`iic/speech_campplus_sv_en_voxceleb_16k`. ONNX export distributed via
sherpa-onnx releases.

# sherpa-onnx 2.0.4

Faraday uses sherpa-onnx 2.0.4 (Apache-2.0) for Whisper recognition, Piper
speech, voice activity detection and speaker embeddings. Source:
https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.4
commit `4d40f91e0ddedf4bc7937aee5a2ca5862785a745`. This release removed the
GPL espeak-ng and piper-phonemize libraries from the sherpa-onnx runtime.

# Piper pronunciation lexicons

Speech no longer uses espeak-ng-data. Faraday ships two pronunciation
lexicons:

- `app/src/main/assets/voice/lexicon-en-gb.txt` — British English. Built from
  WikiPron `eng_latn_uk_broad.tsv` (Wiktionary, CC BY-SA 4.0) plus CMUdict
  0.7b fallback rows converted from ARPABET by Faraday, without espeak-ng.
  WikiPron: https://github.com/CUNY-CL/wikipron
  CMUdict: https://github.com/cmusphinx/cmudict
  CMUdict is Copyright Carnegie Mellon University; redistribution is
  permitted for commercial use if the copyright notice is retained.
- `app/src/main/assets/voice/lexicon-fr.txt` — French. Built from WikiPron
  `fra_latn_broad.tsv` (Wiktionary, CC BY-SA 4.0).

The official sherpa-onnx `lexicon-en-us.txt` / generator output is not used:
those pronunciations were produced with piper-phonemize/espeak-ng. The
AACTools/voicegarden-lexicons English bundles were also not used: their
published notes say some rows were kept only where espeak-ng agreed.

Share-alike applies to the Wiktionary-derived lexicon files. Whether that
affects a commercial app licence is a legal question and is not decided here.


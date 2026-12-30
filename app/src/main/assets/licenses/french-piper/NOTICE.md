# French Piper voice attribution

Faraday downloads a modified `fr_FR-siwis-medium` Piper archive from the
Faraday `piper-voices-no-espeak-v1` prerelease. The archive is the upstream
Sherpa-ONNX voice with `espeak-ng-data` removed; model weights, tokens,
config and MODEL_CARD are unchanged. The model card identifies French
(France), one speaker, medium quality, and a 22,050 Hz sample rate. Its
model card lists the dataset at
https://datashare.is.ed.ac.uk/handle/10283/2353 under CC-BY 4.0.

The model was finetuned from the Lessac medium voice. The upstream model card
is included in the downloaded model directory.

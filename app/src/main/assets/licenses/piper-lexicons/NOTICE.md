# Piper pronunciation lexicons

Faraday's Piper voices use on-device lexicons instead of espeak-ng.

## British English

`lexicon-en-gb.txt` is derived from:

- WikiPron `eng_latn_uk_broad.tsv`, mined from English Wiktionary.
  Data licence: CC BY-SA 4.0. Attribute Wiktionary contributors and
  CUNY-CL/wikipron. https://github.com/CUNY-CL/wikipron
- CMU Pronouncing Dictionary (CMUdict), used only for words missing from
  the British WikiPron list. Converted from ARPABET to Piper phones by
  Faraday. CMUdict permits commercial use if the copyright notice is kept.
  https://github.com/cmusphinx/cmudict

## French

`lexicon-fr.txt` is derived from WikiPron `fra_latn_broad.tsv`, mined from
French Wiktionary. Data licence: CC BY-SA 4.0.

## Not used

- espeak-ng / piper-phonemize (GPL)
- sherpa-onnx generated English lexicons phonemized with espeak-ng
- voicegarden / floravox bundles whose notes record espeak-ng filtering

The Northern English Male and French Siwis acoustic models are unchanged.
Their dataset licences remain those on the packaged MODEL_CARD files:
Northern English Male is CC BY-SA 4.0 (OpenSLR 83); French Siwis is
CC BY 4.0. Runtime downloads use Faraday archives that omit
`espeak-ng-data`. Those archives are published at
https://github.com/battlesbudz/Faraday/releases/tag/piper-voices-no-espeak-v1.

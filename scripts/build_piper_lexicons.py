#!/usr/bin/env python3
"""Build Piper lexicons from WikiPron and CMUdict. Never calls espeak-ng."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSET_DIR = ROOT / "app/src/main/assets/voice"

# Piper tokens are single Unicode codepoints. Combining marks stay separate.
DROP = {
    "͡", "͜", "ʰ", "ʱ", "ʷ", "ʼ", "ˀ", "ˠ", "̃"[:0],  # placeholder, filled below
}
DROP = {"͡", "͜", "(", ")", "⁽", "⁾", "↓", "~", "‿"}

CHAR_MAP = {
    "r": None,  # language-specific
    "g": "ɡ",
    "ɫ": "l",
    "ɬ": "l",
    "ä": "a",
    "ã": "ɑ",
    "ẽ": "e",
    "ĩ": "i",
    "õ": "o",
    "ü": "u",
    "ɑ̃": None,
    "ɛ̃": None,
    "ɔ̃": None,
    "œ̃": None,
}

UK_MULTI = {
    "aː": ["ɑ", "ː"],
    "eː": ["e", "ɪ"],
    "oː": ["ɔ", "ː"],
    "iː": ["i", "ː"],
    "uː": ["u", "ː"],
    "ɔː": ["ɔ", "ː"],
    "ɑː": ["ɑ", "ː"],
    "ɜː": ["ɜ", "ː"],
    "eɪ": ["e", "ɪ"],
    "əʊ": ["ə", "ʊ"],
    "oʊ": ["ə", "ʊ"],
    "aɪ": ["a", "ɪ"],
    "aʊ": ["a", "ʊ"],
    "ɔɪ": ["ɔ", "ɪ"],
    "ɪə": ["ɪ", "ə"],
    "eə": ["ɛ", "ə"],
    "ʊə": ["ʊ", "ə"],
    "tʃ": ["t", "ʃ"],
    "dʒ": ["d", "ʒ"],
}

FR_MULTI = {
    "aː": ["a"],
    "eː": ["e"],
    "iː": ["i"],
    "oː": ["o"],
    "uː": ["u"],
    "yː": ["y"],
    "øː": ["ø"],
    "œː": ["œ"],
    "ɛː": ["ɛ"],
    "ɑː": ["ɑ"],
    "ɔː": ["ɔ"],
    "ɑ̃": ["ɑ", "̃"],
    "ɑ̃ː": ["ɑ", "̃"],
    "ɛ̃": ["ɛ", "̃"],
    "ɔ̃": ["ɔ", "̃"],
    "œ̃": ["œ", "̃"],
    "æ̃": ["æ", "̃"],
    "tʃ": ["t", "ʃ"],
    "dʒ": ["d", "ʒ"],
    "ts": ["t", "s"],
    "dz": ["d", "z"],
}

ARPABET = {
    "AA": ["ɑ"],
    "AE": ["æ"],
    "AH": ["ʌ"],
    "AO": ["ɔ", "ː"],
    "AW": ["a", "ʊ"],
    "AY": ["a", "ɪ"],
    "B": ["b"],
    "CH": ["t", "ʃ"],
    "D": ["d"],
    "DH": ["ð"],
    "EH": ["ɛ"],
    "ER": ["ɜ", "ː"],
    "EY": ["e", "ɪ"],
    "F": ["f"],
    "G": ["ɡ"],
    "HH": ["h"],
    "IH": ["ɪ"],
    "IY": ["i", "ː"],
    "JH": ["d", "ʒ"],
    "K": ["k"],
    "L": ["l"],
    "M": ["m"],
    "N": ["n"],
    "NG": ["ŋ"],
    "OW": ["ə", "ʊ"],
    "OY": ["ɔ", "ɪ"],
    "P": ["p"],
    "R": ["ɹ"],
    "S": ["s"],
    "SH": ["ʃ"],
    "T": ["t"],
    "TH": ["θ"],
    "UH": ["ʊ"],
    "UW": ["u", "ː"],
    "V": ["v"],
    "W": ["w"],
    "Y": ["j"],
    "Z": ["z"],
    "ZH": ["ʒ"],
}

# British LOT/CLOTH: CMU AA is often ɒ in southern British; northern Piper was
# trained on mixed northern speech. Keep ɑ which exists in the token set.
BRITISH_AA = ["ɒ"]


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_tokens(path: Path) -> set[str]:
    tokens = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line:
            continue
        if line[0] == " " and line[1:].strip().isdigit():
            tokens.add(" ")
            continue
        symbol = line.rsplit(" ", 1)[0]
        tokens.add(symbol)
    return tokens


def split_ipa(raw: str, language: str, tokens: set[str]) -> list[str] | None:
    text = raw.replace("͡", "").replace("͜", "").replace("ˈ", "").replace("ˌ", "")
    phones: list[str] = []
    i = 0
    multi = UK_MULTI if language == "en" else FR_MULTI
    keys = sorted(multi, key=len, reverse=True)
    while i < len(text):
        if text[i].isspace():
            i += 1
            continue
        matched = False
        for key in keys:
            if text.startswith(key, i):
                phones.extend(multi[key])
                i += len(key)
                matched = True
                break
        if matched:
            continue
        ch = text[i]
        i += 1
        if ch in DROP:
            continue
        if ch == "r":
            ch = "ɹ" if language == "en" else "ʁ"
        elif ch == "g":
            ch = "ɡ"
        elif ch in {"ɫ", "ɬ"}:
            ch = "l"
        elif ch in {"ä"}:
            ch = "a"
        elif ch in {"ã"}:
            phones.extend(["ɑ", "̃"] if language == "fr" else ["ɑ"])
            continue
        elif ch in {"ẽ"}:
            phones.extend(["e", "̃"] if language == "fr" else ["e"])
            continue
        elif ch in {"ĩ"}:
            phones.extend(["i", "̃"] if language == "fr" else ["i"])
            continue
        elif ch in {"õ"}:
            phones.extend(["o", "̃"] if language == "fr" else ["o"])
            continue
        elif ch in {"ü"}:
            ch = "u"
        elif ch in {"ɾ", "ʀ", "r"} and language == "fr":
            ch = "ʁ"
        if ch in tokens:
            phones.append(ch)
            continue
        # Combining marks that Piper already tokenizes.
        if ch in {"̃", "ː", "̯", "̩", "̪"} and ch in tokens:
            phones.append(ch)
            continue
        return None
    return phones or None


def convert_arpabet(pron: str, tokens: set[str]) -> list[str] | None:
    phones: list[str] = []
    parts = pron.split()
    for index, part in enumerate(parts):
        stress = ""
        base = part
        if part[-1:].isdigit():
            stress = part[-1]
            base = part[:-1]
        mapped = ARPABET.get(base)
        if mapped is None:
            return None
        if base == "AA":
            mapped = BRITISH_AA
        if base == "AH" and stress == "0":
            mapped = ["ə"]
        if stress == "1":
            phones.append("ˈ")
        elif stress == "2":
            phones.append("ˌ")
        phones.extend(mapped)
    if any(p not in tokens for p in phones):
        return None
    return phones


def score_phones(phones: list[str], language: str) -> int:
    score = 0
    joined = " ".join(phones)
    if language == "en":
        score += phones.count("ɹ") * 2
        score += phones.count("ə")
        if "ə ʊ" in joined:
            score += 2
        score -= phones.count("ɚ") * 3
    else:
        score += phones.count("ʁ") * 3
        score -= phones.count("ɾ") * 3
        score += phones.count("̃")
    return score


def add_entry(lexicon: dict[str, list[str]], word: str, phones: list[str], language: str) -> None:
    key = " ".join(word.strip().lower().split())
    if not key or "||" in key or key.startswith("#"):
        return
    previous = lexicon.get(key)
    if previous is None or score_phones(phones, language) > score_phones(previous, language):
        lexicon[key] = phones


def load_wikipron(path: Path, language: str, tokens: set[str], lexicon: dict[str, list[str]]) -> int:
    kept = 0
    for line in path.read_text(encoding="utf-8").splitlines():
        if "\t" not in line:
            continue
        word, ipa = line.split("\t", 1)
        phones = split_ipa(ipa, language, tokens)
        if phones:
            add_entry(lexicon, word, phones, language)
            kept += 1
    return kept


def load_cmudict(path: Path, tokens: set[str], lexicon: dict[str, list[str]]) -> int:
    added = 0
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith(";;;"):
            continue
        word, pron = line.split(" ", 1)
        word = word.split("(", 1)[0]
        if word.lower() in lexicon:
            continue
        phones = convert_arpabet(pron, tokens)
        if phones:
            add_entry(lexicon, word, phones, "en")
            added += 1
    return added


def write_lexicon(path: Path, lexicon: dict[str, list[str]], header: list[str]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as out:
        for line in header:
            out.write(f"# {line}\n")
        for word in sorted(lexicon):
            out.write(f"{word} || {' '.join(lexicon[word])}\n")


def extra_english() -> dict[str, list[str]]:
    return {
        "faraday": ["ˈ", "f", "æ", "ɹ", "ə", "d", "e", "ɪ"],
        "andrea": ["ˈ", "æ", "n", "d", "ɹ", "e", "ɪ", "ə"],
        "battles": ["ˈ", "b", "æ", "t", "ə", "l", "z"],
        "budz": ["ˈ", "b", "ʌ", "d", "z"],
        "nathaniel": ["n", "ə", "ˈ", "θ", "æ", "n", "j", "ə", "l"],
        "sophia": ["s", "ə", "ˈ", "f", "i", "ː", "ə"],
        "a": ["ˈ", "e", "ɪ"],
        "i": ["ˈ", "a", "ɪ"],
        "ay": ["ˈ", "e", "ɪ"],
        "bee": ["ˈ", "b", "i", "ː"],
        "see": ["ˈ", "s", "i", "ː"],
        "dee": ["ˈ", "d", "i", "ː"],
        "ee": ["ˈ", "i", "ː"],
        "ef": ["ˈ", "ɛ", "f"],
        "gee": ["ˈ", "d", "ʒ", "i", "ː"],
        "aitch": ["ˈ", "e", "ɪ", "t", "ʃ"],
        "eye": ["ˈ", "a", "ɪ"],
        "jay": ["ˈ", "d", "ʒ", "e", "ɪ"],
        "kay": ["ˈ", "k", "e", "ɪ"],
        "el": ["ˈ", "ɛ", "l"],
        "em": ["ˈ", "ɛ", "m"],
        "en": ["ˈ", "ɛ", "n"],
        "oh": ["ˈ", "ə", "ʊ"],
        "pee": ["ˈ", "p", "i", "ː"],
        "cue": ["ˈ", "k", "j", "u", "ː"],
        "ar": ["ˈ", "ɑ", "ː"],
        "ess": ["ˈ", "ɛ", "s"],
        "tee": ["ˈ", "t", "i", "ː"],
        "you": ["ˈ", "j", "u", "ː"],
        "vee": ["ˈ", "v", "i", "ː"],
        "doubleyou": ["ˈ", "d", "ʌ", "b", "ə", "l", "j", "u", "ː"],
        "ex": ["ˈ", "ɛ", "k", "s"],
        "why": ["ˈ", "w", "a", "ɪ"],
        "zed": ["ˈ", "z", "ɛ", "d"],
        "am": ["ˈ", "æ", "m"],
        "pm": ["ˈ", "p", "i", "ː", "ˈ", "ɛ", "m"],
    }


def extra_french() -> dict[str, list[str]]:
    return {
        "faraday": ["f", "a", "ʁ", "a", "d", "ɛ"],
        "andrea": ["ɑ", "̃", "d", "ʁ", "e", "a"],
        "battles": ["b", "a", "t", "œ", "l", "s"],
        "budz": ["b", "y", "d", "z"],
        "nathaniel": ["n", "a", "t", "a", "n", "j", "ɛ", "l"],
        "sophia": ["s", "ɔ", "f", "j", "a"],
        "siwis": ["s", "i", "w", "i", "s"],
        "bé": ["b", "e"],
        "cé": ["s", "e"],
        "dé": ["d", "e"],
        "effe": ["ɛ", "f"],
        "gé": ["ʒ", "e"],
        "ache": ["a", "ʃ"],
        "ji": ["ʒ", "i"],
        "ka": ["k", "a"],
        "elle": ["ɛ", "l"],
        "emme": ["ɛ", "m"],
        "enne": ["ɛ", "n"],
        "pé": ["p", "e"],
        "ku": ["k", "y"],
        "erre": ["ɛ", "ʁ"],
        "esse": ["ɛ", "s"],
        "té": ["t", "e"],
        "vé": ["v", "e"],
        "doublevé": ["d", "u", "b", "l", "ə", "v", "e"],
        "ixe": ["i", "k", "s"],
        "grec": ["ɡ", "ʁ", "ɛ", "k"],
        "zède": ["z", "ɛ", "d"],
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--uk", type=Path, required=True)
    parser.add_argument("--fr", type=Path, required=True)
    parser.add_argument("--cmudict", type=Path, required=True)
    parser.add_argument("--en-tokens", type=Path, required=True)
    parser.add_argument("--fr-tokens", type=Path, required=True)
    args = parser.parse_args()

    en_tokens = load_tokens(args.en_tokens)
    fr_tokens = load_tokens(args.fr_tokens)
    english: dict[str, list[str]] = {}
    french: dict[str, list[str]] = {}
    uk_kept = load_wikipron(args.uk, "en", en_tokens, english)
    cmu_added = load_cmudict(args.cmudict, en_tokens, english)
    fr_kept = load_wikipron(args.fr, "fr", fr_tokens, french)
    for word, phones in extra_english().items():
        english[word] = phones
    for word, phones in extra_french().items():
        french.setdefault(word, phones)

    write_lexicon(
        ASSET_DIR / "lexicon-en-gb.txt",
        english,
        [
            "Faraday British English Piper lexicon",
            "WikiPron eng_latn_uk_broad.tsv, Wiktionary CC BY-SA 4.0",
            "CMUdict fallback converted from ARPABET without espeak-ng",
            f"WikiPron rows kept: {uk_kept}",
            f"CMUdict rows added: {cmu_added}",
            f"Entries: {len(english)}",
        ],
    )
    write_lexicon(
        ASSET_DIR / "lexicon-fr.txt",
        french,
        [
            "Faraday French Piper lexicon",
            "WikiPron fra_latn_broad.tsv, Wiktionary CC BY-SA 4.0",
            f"WikiPron rows kept: {fr_kept}",
            f"Entries: {len(french)}",
        ],
    )
    print(f"English entries: {len(english)} (WikiPron {uk_kept}, CMUdict {cmu_added})")
    print(f"French entries: {len(french)} (WikiPron {fr_kept})")
    print("en", sha256(ASSET_DIR / "lexicon-en-gb.txt"))
    print("fr", sha256(ASSET_DIR / "lexicon-fr.txt"))


if __name__ == "__main__":
    main()

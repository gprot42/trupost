#!/usr/bin/env python3
"""Checks translated strings.xml files against the English ones.

    scripts/check_translations.py es pt de

For each language and each module it reports: a missing or extra string, a placeholder (%1$s, %2$d …) that
differs from the English, an apostrophe that isn't escaped, and a plural that lacks a form the language needs.
Exits 1 if anything is wrong.
"""
import glob
import re
import sys
import xml.etree.ElementTree as ET

PLURAL_FORMS = {"es": {"one", "many", "other"}, "pt": {"one", "many", "other"}, "de": {"one", "other"}}
PLACEHOLDER = re.compile(r"%(?:\d+\$)?[sd]|%%")


def entries(path):
    """name -> text for strings, name -> {quantity: text} for plurals; skips translatable="false"."""
    root = ET.parse(path).getroot()
    out = {}
    for node in root:
        if node.get("translatable") == "false":
            continue
        if node.tag == "string":
            out[node.get("name")] = "".join(node.itertext())
        elif node.tag == "plurals":
            out[node.get("name")] = {item.get("quantity"): "".join(item.itertext()) for item in node}
    return out


def placeholders(text):
    return sorted(p for p in PLACEHOLDER.findall(text) if p != "%%")


def bad_apostrophe(text):
    return re.search(r"(?<!\\)'", text) is not None and not (text.startswith('"') and text.endswith('"'))


def check(lang):
    problems = []
    for english in sorted(glob.glob("**/src/main/res/values/strings.xml", recursive=True)):
        if "/build/" in english:
            continue
        translated = english.replace("/values/", f"/values-{lang}/")
        try:
            raw = open(translated, encoding="utf-8").read()
            theirs = entries(translated)
        except FileNotFoundError:
            problems.append(f"{translated}: missing file")
            continue
        except ET.ParseError as e:
            problems.append(f"{translated}: not valid XML ({e})")
            continue
        ours = entries(english)
        for name in ours.keys() - theirs.keys():
            problems.append(f"{translated}: missing {name}")
        for name in theirs.keys() - ours.keys():
            problems.append(f"{translated}: extra {name}")
        for name in ours.keys() & theirs.keys():
            a, b = ours[name], theirs[name]
            if isinstance(a, dict) != isinstance(b, dict):
                problems.append(f"{translated}: {name} is not the same kind (string/plurals)")
            elif isinstance(a, dict):
                lacking = PLURAL_FORMS[lang] - b.keys()
                if lacking:
                    problems.append(f"{translated}: plural {name} lacks {sorted(lacking)}")
                wanted = placeholders(a.get("other", ""))
                for quantity, text in b.items():
                    if quantity != "one" and placeholders(text) != wanted:
                        problems.append(f"{translated}: plural {name}/{quantity} placeholders {placeholders(text)} != {wanted}")
            elif placeholders(a) != placeholders(b):
                problems.append(f"{translated}: {name} placeholders {placeholders(b)} != {placeholders(a)}")
        # Unescaped apostrophes break the Android resource compiler; look at the raw text of each element.
        for match in re.finditer(r"<(?:string|item)[^>]*>(.*?)</(?:string|item)>", raw, re.S):
            if bad_apostrophe(match.group(1)):
                problems.append(f"{translated}: unescaped apostrophe in: {match.group(1)[:60]}")
    return problems


if __name__ == "__main__":
    languages = sys.argv[1:] or sorted(PLURAL_FORMS)
    failed = False
    for language in languages:
        found = check(language)
        failed = failed or bool(found)
        print(f"{language}: {'OK' if not found else str(len(found)) + ' problem(s)'}")
        for line in found[:200]:
            print("  " + line)
    sys.exit(1 if failed else 0)

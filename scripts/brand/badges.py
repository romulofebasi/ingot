#!/usr/bin/env python3
"""Generate the Ingot badges in docs/assets/badges (ING-22).

Two styles share one template so every surface draws the same badge:

- flat: 20 px high, shields.io proportions, for README badge rows.
- hallmark: 28 px plaque with clipped corners, echoing the lockfile hallmark.

The febasi.com.br badge endpoint renders the same template with a dynamic message,
so change the geometry here and there together (docs/brand.md).

Usage: python3 scripts/brand/badges.py   (writes the SVGs and prints the shields.io URLs)
"""

import base64
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT = ROOT / "docs" / "assets" / "badges"

INK = "#1a1712"
PAPER = "#efebe0"
COPPER = "#E8794A"
COPPER_LIGHT = "#FFC4A3"

# The cast mark (docs/assets/brand/mark.svg) on a 24 unit grid.
MARK = (
    '<mask id="{id}" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24">'
    '<rect width="24" height="24" fill="#fff"/><path d="M1 15H22" stroke="#000" stroke-width="1.6"/>'
    '<circle cx="12" cy="15" r="3.1" fill="#000"/><circle cx="12" cy="15" r="1.45" fill="#fff"/></mask>'
    '<g mask="url(#{id})" fill="{color}" stroke="{color}" stroke-linejoin="round" stroke-width="1.2">'
    '<path d="M3 18.6H21L18.2 11.6H5.8Z"/><path d="M7 9.7H17L15.2 5.6H8.8Z"/></g>'
)

# Verdana 11 px advance widths (the font shields.io measures with), rounded.
WIDE = {"m": 10.7, "w": 8.9, "M": 10.4, "W": 11.2}
NARROW = {"i": 3.0, "l": 3.0, "j": 3.3, "t": 4.3, "f": 3.9, "r": 4.7, " ": 3.9, ".": 3.9, ":": 4.6, "-": 4.6, "I": 4.2}


def text_width(s: str, size: float = 11) -> float:
    w = 0.0
    for c in s:
        if c in WIDE:
            w += WIDE[c]
        elif c in NARROW:
            w += NARROW[c]
        elif c.isdigit():
            w += 7.0
        elif c.isupper():
            w += 7.5
        else:
            w += 6.6
    return w * size / 11


def flat(message: str, color: str = COPPER, label: str = "ingot") -> str:
    icon = 14
    left = round(6 + icon + 4 + text_width(label) + 6)
    right = round(6 + text_width(message) + 6)
    total = left + right
    mark = MARK.format(id="m", color=COPPER_LIGHT)
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{total}" height="20" viewBox="0 0 {total} 20" role="img" '
        f'aria-label="{label}: {message}"><title>{label}: {message}</title>'
        f'<clipPath id="r"><rect width="{total}" height="20" rx="3"/></clipPath>'
        f'<g clip-path="url(#r)"><rect width="{left}" height="20" fill="{INK}"/>'
        f'<rect x="{left}" width="{right}" height="20" fill="{color}"/></g>'
        f'<g transform="translate(5 3) scale(0.5833)">{mark}</g>'
        f'<g font-family="Verdana,DejaVu Sans,sans-serif" font-size="11" text-rendering="geometricPrecision">'
        f'<text x="{6 + icon + 4}" y="14" fill="{PAPER}">{label}</text>'
        f'<text x="{left + right / 2:.1f}" y="14" fill="{INK}" text-anchor="middle">{message}</text></g></svg>\n'
    )


def hallmark(message: str, dark: bool) -> str:
    fg = COPPER_LIGHT if dark else "#9E3F1C"
    bg = "#140904" if dark else PAPER
    label = "INGOT"
    # Bold Verdana runs about 15% wider; letter-spacing adds 1 unit per character.
    lw = text_width(label, 9) * 1.15 + len(label)
    mw = text_width(message.upper(), 9) * 1.15 + len(message)
    split = round(8 + 16 + 5 + lw + 8)
    total = round(split + 9 + mw + 10)
    mark = MARK.format(id="h", color=fg)
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{total}" height="28" viewBox="0 0 {total} 28" role="img" '
        f'aria-label="Ingot {message}"><title>Ingot {message}</title>'
        f'<path d="M5 1H{total - 5}L{total - 1} 5V23L{total - 5} 27H5L1 23V5Z" fill="{bg}" stroke="{fg}" stroke-width="1.4" '
        f'stroke-linejoin="round"/><path d="M{split} 6V22" stroke="{fg}" stroke-width="0.8" opacity="0.55"/>'
        f'<g transform="translate(7 6) scale(0.6667)">{mark}</g>'
        f'<g fill="{fg}" font-family="Verdana,DejaVu Sans,sans-serif" font-size="9" font-weight="700" letter-spacing="1">'
        f'<text x="{8 + 16 + 5}" y="17.5">{label}</text>'
        f'<text x="{split + 9}" y="17.5">{message.upper()}</text></g></svg>\n'
    )


BADGES = {
    "package": "Your library ships an ingot.toml and semver tags: consumers can depend on it from git.",
    "pinned": "Your build verifies an ingot.lock: every dependency is pinned by commit and content hash.",
    "git-native": "General: the project uses Ingot.",
}


def shields_url(message: str) -> str:
    mark = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">' + MARK.format(id="m", color=COPPER_LIGHT) + "</svg>"
    logo = base64.b64encode(mark.encode()).decode()
    return (f"https://img.shields.io/badge/ingot-{message.replace('-', '--')}-{COPPER[1:]}"
            f"?labelColor={INK[1:]}&logo=data:image/svg%2bxml;base64,{logo}")


def copper_editions() -> None:
    brand = ROOT / "docs" / "assets" / "brand"
    stamp = (brand / "assay-stamp.svg").read_text().replace("currentColor", COPPER)
    (brand / "assay-stamp-copper.svg").write_text(stamp)
    hall = (brand / "hallmark.svg").read_text().replace("currentColor", COPPER)
    # The README example: the money-java entry used throughout the documentation.
    hall = hall.replace(">5be2d4<", ">41d79b<")
    (brand / "hallmark-copper.svg").write_text(hall)


def main() -> None:
    copper_editions()
    OUT.mkdir(parents=True, exist_ok=True)
    for message in BADGES:
        (OUT / f"ingot-{message}.svg").write_text(flat(message))
        (OUT / f"ingot-{message}-hallmark-dark.svg").write_text(hallmark(message, dark=True))
        (OUT / f"ingot-{message}-hallmark-light.svg").write_text(hallmark(message, dark=False))
        print(f"{message}: {shields_url(message)}")


if __name__ == "__main__":
    main()

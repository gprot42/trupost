# Trupost brand files

| File | Use |
|---|---|
| `logo.svg`, `logo.png` | The mark and the name, for light backgrounds |
| `logo-on-dark.svg`, `logo-on-dark.png` | The same for dark backgrounds |
| `icon.svg`, `icon.png` | The icon on its rounded tile |
| `icon-square.svg` | The icon with square corners; `../store/icon-512.png` is rendered from it for Google Play |
| `concept.jpg` | The Grok Imagine sketch the mark was redrawn from |
| `spinner-concept.jpg` | The Grok Imagine design the refresh compass (`CompassSpinner` in core:designsystem) was drawn from |

The launcher icon in the app (`app/src/main/res/drawable/ic_launcher_*.xml`) and every SVG here are written by
`scripts/brand_assets.py`, so the mark is described in one place. To change it, edit the script and run:

```
pip install fonttools
python3 scripts/brand_assets.py
cd docs/brand
rsvg-convert -w 512 -h 512 icon.svg -o icon.png
rsvg-convert -w 512 -h 512 icon-square.svg -o ../store/icon-512.png
rsvg-convert -h 288 logo.svg -o logo.png
rsvg-convert -h 288 logo-on-dark.svg -o logo-on-dark.png
```

Colours: night indigo `#2B3078` to `#14173F`, paper `#FBFAF7`, tick green `#3DDC97` (`#12A56B` on light
backgrounds), ink `#1B1F4B`. The name is set in Inter SemiBold (SIL Open Font License), drawn as outlines.

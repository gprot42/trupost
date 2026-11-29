# Screen sizes

Trupost is checked at the screen sizes people actually use, two ways.

## Screenshot tests (every build)

`./gradlew verifyRoborazziDebug` compares the inbox and compose screens with recorded images at:

| Size | What it stands for |
|---|---|
| 360 × 800 dp, text at 130% and 200% | The narrowest common phones (Redmi, OPPO, vivo, Tecno budget models), with large text |
| 412 × 915 dp (Pixel 7) | The usual Galaxy A/S and Pixel width |
| 749 × 832 dp | An unfolded Galaxy Z Fold |
| 1280 × 800 dp and 800 × 1280 dp | Tablets, both ways round |
| 923 × 411 dp | A phone on its side |

The sizes are in `core/designsystem/.../ScreenSizes.kt`. After an intended change, `./gradlew recordRoborazziDebug`
records new images; look at them before committing.

## The whole app on an emulator (before a release)

`scripts/screen-audit/audit.py` runs the installed debug app on the emulator at 32 screen profiles: the 25 best-selling
Android phones of 2026 (Galaxy A07, A17, A26, A36, A56, S26, S26+, S26 Ultra, Z Flip7, Z Fold7 folded and open;
Redmi A5, 15C, Note 15, Note 15 Pro; Xiaomi 17; Pixel 10, 10 Pro XL, 10a; OnePlus 15; moto g; OPPO A5; vivo Y29;
Honor X9c; Tecno Spark), tablets in both orientations, the smallest phone with 130% and 200% text, and a phone on its
side. It sets each screen's size and density (`adb shell wm size` / `wm density`), opens the inbox, a conversation,
compose, Settings, Masked addresses and Privacy and security, and screenshots each. `sheets.py` then puts each
screen's results side by side.

```bash
python3 scripts/screen-audit/audit.py              # all profiles (about an hour); or name some: galaxy-a07 pixel-tablet
python3 scripts/screen-audit/sheets.py 8           # contact sheets, 8 per row, in scripts/screen-audit/sheets/
```

It expects the demo mailbox and the local test server's mail (it opens "Photos from the crag"), and resets the
emulator's screen and text size when it finishes. Densities are the makers' usual defaults, so each profile has the
real phone's size in dp, which is what layout depends on.

## Rules the layouts follow

- Below 600 dp wide, one pane; from 600 dp (tablets, unfolded foldables, phones on their side) the conversation opens
  beside the list.
- Settings, compose and the buttons under a message stay at a readable width (at most 720 dp, 640 dp for the buttons)
  on wide screens.
- Text never breaks inside a word: rows of tabs scroll sideways, and a notice's button moves under its text at
  very large text sizes.
- On phones, the compose toolbar keeps Attach and Send and puts the rest behind "More options".

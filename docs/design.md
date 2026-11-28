# Design system

The app's own visual language. The principles are in [README.md](../README.md#design-direction). This page covers how they're implemented.

## Where things live
| What | File |
|---|---|
| Colour tokens (light/dark) | `core/designsystem/.../theme/Palette.kt` |
| Theme, extra colours, shapes, spacing, motion | `core/designsystem/.../theme/Theme.kt` |
| Type scale | `core/designsystem/.../theme/Type.kt` |
| Icon set (the app's own line icons) | `core/designsystem/.../icon/MailIcons.kt` |
| Components | `core/designsystem/.../component/` |

## Identity
- **Paper and ink.** Warm off-white or near-black backgrounds with high-contrast text. Unlike most Material apps, the app does not take its colours from the wallpaper.
- **The icon's colours.** Night indigo for primary actions and selection, and the green of the tick for unread mail; on dark backgrounds the tick's mint is the accent. Nothing else is coloured for decoration.
- **Category tints.** Amber for packages, indigo for travel, rose for bills and green for protection, used only on small chips and Today cards.
- **Email bodies sit on a white "sheet"** in both themes, because emails are designed for white.

## Components
`MessageRow`, `LargeTitle`, `Notice`, `PrivacyShield`, `TodayStrip`/`TodayCard`, `BottomDock`, `AccountButton`, `ListRow`, `InitialBadge`, `AttachmentTile`, `EmptyState`, `ListDivider`.

## Accessibility rules (checked)
- Every text colour pair meets WCAG AA (4.5:1). `PaletteContrastTest` fails the build if a palette change breaks this.
- Unread state never depends on colour alone: it's shown by a dot, bold text and an accent-coloured date.
- Touch targets are at least 48dp, and icon-only buttons have content descriptions.
- Layouts hold at 200% font size (see the `gallery_font200` screenshot and the emulator check).

## Screenshot tests
Reference images live in `src/test/screenshots/` in `core/designsystem` and `feature/inbox`.

```bash
./gradlew recordRoborazziDebug   # update reference images after an intentional change
./gradlew verifyRoborazziDebug   # compare against references
```
A plain `./gradlew test` (which CI runs) renders every screenshot to catch crashes, but doesn't compare pixels. Font rendering differs between macOS and Linux, so pixel comparison should run on one fixed OS.

## Trying the design without a Gmail account
Debug builds have **Load a demo mailbox** under Settings → About, and **Try with a demo mailbox** in the account switcher (never on the first-run welcome screen). It loads fictional sample mail: threads, a tracker pixel, attachments, a long-name stress test.

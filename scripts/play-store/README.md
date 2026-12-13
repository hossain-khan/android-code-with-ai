# Play Store Listing Assets: Operator Runbook

Reproducible capture, generation, QA, and upload workflow for the CodeMateX Google Play
listing and GitHub README visuals.

- **Design contract**: [`DESIGN_SPEC.md`](./DESIGN_SPEC.md)
- **Config manifest**: [`config.v1.36.0.json`](./config.v1.36.0.json)
- **Generator**: [`generate_listing_assets.py`](./generate_listing_assets.py)
- **Outputs**: `project-resources/google-play/generated/<version>/`
- **README banners**: `project-resources/banner/readme-banner-{dark,light}.png`

---

## Phase 0 - Prerequisites

| Requirement | Check |
|---|---|
| Python 3.9+ | `python3 --version` |
| Pillow | `python3 -c "import PIL; print(PIL.__version__)"` (install with `pip3 install pillow`) |
| Chrome or Chromium | `/Applications/Google Chrome.app` on macOS, or set `CHROME_BIN` |
| Config + source screenshots | all `screenshots` slots in the config must resolve to real files |

For emulator captures only (Phase 1):

| Requirement | Check |
|---|---|
| `android` CLI + `adb` | `android --version` |
| Target APK | signed release preferred: `./gradlew assembleRelease` |
| Emulator | phone AVD and a 10-inch tablet AVD |

---

## Phase 1 - Capture Raw Screenshots (only when UI changed)

Skip this phase when the existing capture sets still represent the shipped UI.

1. Boot the phone and 10-inch tablet AVDs with the `android-cli` skill or Android Studio.
2. `adb uninstall dev.hossain.codematex`, then install the APK so debug and release
   signatures never collide.
3. Use Light mode with realistic demo data. Never expose real API keys, tokens, or emails.
4. Walk the storyboard screens: home, courses, lesson, chat, models, code preview.
5. Save to a versioned directory:

   ```text
   project-resources/screenshots/<device>-<YYYY.MM.DD>-v<X.Y.Z>/
     01_home.png
     02_courses.png
     ...
   ```

6. Build a contact sheet with Pillow and inspect every raw capture for system chrome,
   keyboard overlays, or loading spinners.
7. `adb emu kill` when finished.

---

## Phase 2 - Update the Config Manifest

Create `config.v<X.Y.Z>.json` by copying the previous version:

```bash
cp scripts/play-store/config.v1.36.0.json scripts/play-store/config.v1.37.0.json
```

Then update:

- `version` and `output_dir` (for example `project-resources/google-play/generated/v1.37.0`)
- `screenshots` paths to the new capture set
- `phone_hero` and `phone_slides` copy to match the new value proposition
- `tablet_slides` copy, keeping headlines to 4 to 6 words
- `feature_graphic_variants` copy if branding changed
- `tablet_layouts` stays `["top_header", "side_by_side"]` unless you want a single layout

---

## Phase 3 - Generate

```bash
python3 scripts/play-store/generate_listing_assets.py \
  --config scripts/play-store/config.v1.37.0.json
```

Expected tail:

```text
✓ Verified N assets (exact dimensions, 24-bit RGB)
✓ .../preview-grid.png
```

Optional safe-zone overlay for QA only (keep it outside the repo):

```bash
python3 scripts/play-store/generate_listing_assets.py \
  --config scripts/play-store/config.v1.37.0.json \
  --safezone-preview /tmp/play-store-safezone-qa.png
```

---

## Phase 4 - Quality Gates

Never mark assets ready without passing every gate.

1. **Spec gate**: generator reports zero verification errors.
2. **Full resolution review**: open `preview-grid.png` for gallery flow and every
   individual PNG at native size. Thumbnails hide blur, clipping, and typos.
3. **Safe zone**: on `--safezone-preview` output, confirm icon, eyebrow, title, subtitle,
   and pills are inside `x 154..870`, `y 76..424`. Devices may bleed off the right edge.
4. **Panoramic seam**: phone slides 1 and 2 continue cleanly across the center seam with no
   text or pill collision.
5. **System chrome**: no status bar icons, punch-holes, or gesture pills inside any frame.
6. **Baseline**: phone bezels on slides 3 to 6 sit on one horizontal line.
7. **Copy integrity**: headline matches the screen content, no typos, no one word orphan
   lines.
8. **Privacy**: no keys, tokens, emails, or debug banners visible.

Fix and re-run after every finding. Keep the loop open until all gates pass.

---

## Phase 5 - Select Variants

| Group | Pick |
|---|---|
| Tablet gallery | `top-header_*` (largest screen area) or `side-by-side_*` (most readable at thumbnail size). Upload the chosen set to both tablet slots. |
| Feature graphic | one of the four variants; `three_phone_fan` for breadth, `two_phone_staggered` for UI readability, `single_tablet` for tablet-first, `centered_spotlight` when a promo video play button overlays the banner |
| README banner | both, embedded through `<picture>` with a `prefers-color-scheme` swap |

Record the selection in the PR description so the next release knows what shipped.

---

## Phase 6 - Upload to Play Console

| Play Console slot | Upload from |
|---|---|
| Phone screenshots | `generated/<version>/phone/01..06_*.png` |
| 7-inch and 10-inch tablet screenshots | `generated/<version>/tablet-10inch/<chosen-layout>_*.png` |
| Feature graphic | `generated/<version>/feature-graphic-variants/<chosen>.png` |
| Store listing copy | `project-resources/google-play/store-listing.txt` |
| Release notes | `project-resources/google-play/release-notes/release-notes-v<X.Y.Z>.txt` |

After upload, confirm the Play Console shows 6 phone images, 5 tablet images, and the
feature graphic without rejection warnings.

---

## Troubleshooting

| Symptom | Fix |
|---|---|
| `Chrome not found` | export `CHROME_BIN=/Applications/Google Chrome.app/Contents/MacOS/Google Chrome` |
| Fonts render as generic sans-serif | machine must reach `fonts.googleapis.com`, or set `brand.font_woff2` to a bundled local file |
| Status bar visible inside a frame | raise `crop.phone.top` or `crop.tablet.top` by `0.005` to `0.010` |
| Text clipped at the frame edge | shorten the headline; keep tablet headlines to two lines |
| Asset verification failure | confirm the PNG is 24-bit RGB; the generator rejects alpha channels on store assets |
| Stale assets in the output folder | delete `generated/<version>/` before re-running so removed slots do not linger |

---

## Maintenance Notes

- `play-store-listing-revamp` (agent skill) is the source of this scaffold. When the skill
  updates, re-copy `generate_listing_assets.py` into this folder and diff the behaviour
  changes before regenerating. The `tablet_layouts` prefixed-output support was added this
  way for v1.36.0.
- The committed v1.36.0 gallery is framed from the v1.18.0 (phone) and v1.20.0 (tablet)
  captures. That is acceptable only while the framed UI still matches the shipped build.
- Keep `preview-grid.png` and `feature-graphic-variants-grid.png` committed: they are the
  review artifacts used in pull requests.

# CodeMateX Play Store Asset Design Spec

App-specific brand tokens, storyboard, and dimension contract for the generated Google Play
listing assets and GitHub README hero banners.

- **App**: CodeMateX - Code with AI (`dev.hossain.codematex`)
- **Config manifest**: [`config.v1.36.0.json`](./config.v1.36.0.json)
- **Generator**: [`generate_listing_assets.py`](./generate_listing_assets.py)
- **Output root**: `project-resources/google-play/generated/<version>/`
- **Runbook**: [`README.md`](./README.md)

---

## 1. Brand Tokens

Brand hue is a violet accent (`#8B7CF6`) drawn from the app icon and the Compose theme in
`ui/theme/TopicTheme.kt`.

| Token | Value | Usage |
|---|---|---|
| Accent | `#8B7CF6` | Eyebrow dots, dividers, pill borders, glow gradients |
| Display font | Inter (Google Fonts, weights 300 to 700) | All headlines, subtitles, pills |
| Grain | `0.04` opacity overlay | Subtle paper texture on every ground |

### Grounds

| Theme key | Background | Ink | Notes |
|---|---|---|---|
| `dark` | `#14121F` | `#F4F2FB` | Hero slides, tablet hero, feature graphics, README dark banner |
| `light` | `#F3F1FA` | `#1D1B2B` | Chat and course structure slides |
| `accent_1` | `#BCC8D9` | `#1D1E22` | Cool slate ground |
| `accent_2` | `#D6C9E6` | `#1D1E22` | Muted violet ground |
| `accent_3` | `#E4C6D3` | `#1D1E22` | Warm rose ground |

Accent grounds pull a soft radial highlight from the top corner so cards separate from
Google Play's white page.

### Devices

Tablet and phone frames are matte charcoal gradients (`#2D2925` to `#181614`) with a
2px translucent white border and a deep outer shadow. Frames emerge from the bottom edge on
feature slides and stay fully visible on `side_by_side` slides.

---

## 2. Dimension Contract

| Asset | Size | Format | Play Console slot |
|---|---|---|---|
| Phone gallery | `1080 x 1920` | 24-bit RGB PNG | Phone (minimum 2, ship 6) |
| 10-inch tablet gallery, `top_header` | `1920 x 1200` | 24-bit RGB PNG | 7-inch and 10-inch tablet |
| 10-inch tablet gallery, `side_by_side` | `1920 x 1200` | 24-bit RGB PNG | 7-inch and 10-inch tablet |
| Feature graphic | `1024 x 500` | 24-bit RGB PNG | Feature graphic |
| README hero banner | `1800 x 600` | 24-bit RGB PNG | Not uploaded, GitHub only |
| App icon | `512 x 512` | 32-bit PNG with alpha | Store listing icon |

Feature graphic safe zone (Play's 15% crop): `x 154..870`, `y 76..424`. Branding, title,
subtitle, and pills must stay inside it. Device visuals may bleed off the right or bottom edge.

### Crop policy

Raw device captures are cropped before framing to remove status bars, camera punch-holes,
and gesture pills:

| Mode | Top crop | Bottom crop |
|---|---|---|
| `phone` | `0.04` | `0.02` |
| `tablet` | `0.032` | `0.024` |
| `tablet_fullscreen` | `0.0` | `0.0` |

Increase the top crop by `0.005` to `0.010` if any system chrome still shows inside a frame.

---

## 3. Storyboard

### Phone gallery (`1080 x 1920`, 6 slides)

| # | File | Ground | Eyebrow | Headline | Features |
|---|---|---|---|---|---|
| 1 | `01_hero_left.png` | dark | CODEMATEX | Your AI tutor, fully offline. | Panoramic left half, pills: ON-DEVICE AI, PRIVATE, FREE |
| 2 | `02_hero_right.png` | dark | PRIVATE BY DESIGN | No cloud. No account. | Panoramic right half, seamless seam with slide 1 |
| 3 | `03_chat.png` | light | AI TUTOR | Ask. Learn. See code. | Syntax highlighted streaming answers |
| 4 | `04_courses.png` | accent_1 | GUIDED COURSES | Learn step by step. | Kotlin, Go, Rust, Python course cards |
| 5 | `05_models.png` | accent_2 | OPEN MODELS | Pick your own model. | Gemma, Qwen, Phi download cards |
| 6 | `06_code.png` | accent_3 | MADE FOR CODE | Code that reads well. | Themes, line numbers, one-tap copy |

Slides 1 and 2 are one angled device spanning the seam. Slides 3 to 6 use 4 to 6 word
headlines kept to two lines so every bezel lands on the same horizontal baseline.

### Tablet gallery (`1920 x 1200`, 5 slides, two layouts)

| # | Slide filename | Ground | Eyebrow | Headline |
|---|---|---|---|---|
| 1 | `01_tablet_hero.png` | dark | CODEMATEX | Your offline AI tutor. |
| 2 | `02_tablet_courses.png` | light | GUIDED COURSES | Structured lessons. |
| 3 | `03_tablet_lesson.png` | accent_1 | INTERACTIVE | Read, quiz, repeat. |
| 4 | `04_tablet_chat.png` | accent_2 | LIVE TELEMETRY | Chat with speed stats. |
| 5 | `05_tablet_models.png` | accent_3 | LOCAL MODELS | Run models on-device. |

Both layouts are produced in a single run and prefixed so they can be compared:

- `top-header_*` (`tablet_layouts: ["top_header", "..."]`) - compact centered header
  (218px) above a `1560px` bottom-anchored tablet frame. Largest screen area, zero
  horizontal cutoff.
- `side-by-side_*` (`side_by_side`) - 520px copy column with a divider beside a `~1220px`
  fully visible tablet. Best when the tablet UI must be readable at thumbnail size.

`preview-grid.png` renders one labeled row per layout so you can pick before uploading.

### Feature graphics (`1024 x 500`, 4 variants)

| File | Layout | Content |
|---|---|---|
| `feature-graphic-single-tablet.png` | `single_tablet` | Angled landscape tablet bleeding off the right edge |
| `feature-graphic-three-phone-fan.png` | `three_phone_fan` | Three phones in a symmetric V-fan |
| `feature-graphic-two-phone-staggered.png` | `two_phone_staggered` | Two larger staggered phones, best UI readability |
| `feature-graphic-centered-spotlight.png` | `centered_spotlight` | Brand-only centerpiece, safe for promo video overlays |

All four share the copy: eyebrow `ANDROID AI TUTOR`, title `CodeMateX`, subtitle
`On-device AI coding tutor. Private and offline.`, pills `ON-DEVICE`, `PRIVATE`, `FREE`.

### README hero banners (`1800 x 600`, 2 variants)

`readme-banner-dark.png` and `readme-banner-light.png` render at 2x supersampling
(`3600 x 1200`, Lanczos downscale) with eyebrow `ANDROID AI TUTOR`, title `CodeMateX`, and
pills `ANDROID`, `COMPOSE`, `OPEN SOURCE`. Intended for a `<picture>` element with a
`prefers-color-scheme` swap.

---

## 4. Source Screenshot Inventory

| Slot | Capture set |
|---|---|
| `phone_home`, `phone_courses`, `phone_chat`, `phone_models`, `phone_code`, `phone_lesson` | `project-resources/screenshots/v1.18.0-p10pxl/` |
| `tablet_home`, `tablet_lessons`, `tablet_lesson`, `tablet_chat`, `tablet_models` | `project-resources/screenshots/v1.20.0-pt10/` |

Both sets predate v1.36.0. Regenerate v1.36.0 captures before a listing refresh that changes
visible UI, then point the `screenshots` map at the new paths.

---

## 5. Regeneration

```bash
python3 scripts/play-store/generate_listing_assets.py \
  --config scripts/play-store/config.v1.36.0.json
```

The generator verifies every output for exact dimensions and 24-bit RGB before exiting.

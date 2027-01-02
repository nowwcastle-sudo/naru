# Naru v2.0 — Design System ("Obsidian Ferry & Mineral Alabaster")

Precision machined hardware-instrument design system for **Naru v2.2** (`io.github.nowwcastle.naru`), a source-available (`MITNC-1.0`), zero-knowledge Android context bridge.

Reference anchors: **Nothing OS 3.0**, **Teenage Engineering**, **Linear Mobile**, **Raycast**, **Mullvad VPN**, **Things 3**, and **Apple iOS 18 Control Center / Passwords**.

## 1. Core Principles
- **Machined Tonal Layering (No Heavy Shadows):** Cards sit inside concentric **Double-Bezel (Doppelrand)** enclosures (`outer tray` -> `4dp–5dp` bezel -> `inner core` with concentric radius `inner = outer - padding`), paired with recessed wells for cryptographic keys, Drive paths, and notification previews.
- **Flagship Polarity (Adaptive Day/Night):** Follows system Day/Night mode by default (`system`), with an in-app header toggle (`system` -> `dark` -> `light`). **Obsidian Ferry** (dark) avoids pure `#000000`; **Mineral Alabaster** (light) keeps a calm, paper-like daylight surface.
- **Signal Jade Restraint:** One functional accent (**Signal Jade**) communicates live relay status, encryption active state, and primary actions. Amber (`tertiary`) marks warnings/permissions; Crimson (`error`) marks destructive/ignore actions. Zero generic SaaS blue, zero purple/pink neon, zero glow blobs.
- **Zero Emojis as Icons:** Every glyph is rendered via crisp `1.5dp` stroke rounded-cap vector paths (native `Canvas` drawables in Android, inline `<svg>` on the web).
- **Tabular Precision & Minimum Touch Targets:** Telemetry counters, timestamps, and masked `NARU_KEY` readouts use `tnum` / monospace alignment. All interactive controls maintain `>= 48dp` touch height and `>= 8dp` adjacent separation.

## 2. Adaptive Color Tokens

| Role | Night ("Obsidian Ferry") | Day ("Mineral Alabaster") | Usage |
| :--- | :--- | :--- | :--- |
| `background` | `#121416` | `#F5F6F8` | Root window canvas (`@color/naru_window_bg`) |
| `surface-lowest` | `#0C0E10` | `#ECEEF1` | Recessed vault/preview/path wells |
| `surface-low` | `#1A1C1E` | `#E5E7EB` | Outer bezel tray / header chrome |
| `surface` | `#1E2022` | `#FFFFFF` | Inner card core |
| `surface-high` | `#282A2C` | `#F9FAFB` | Elevated buttons / active tab pill |
| `outline` | `#44544C` | `#9BA8A0` | Focused strokes / high-contrast rules |
| `outline-variant` | `#2B332F` | `#D5DAD7` | Subtle 1dp hardware hairlines |
| `on-surface` | `#E8EAED` | `#16181A` | Primary copy & headings |
| `on-surface-variant` | `#BCCAC0` | `#3D4A42` | Secondary metadata & labels |
| `text-muted` | `#92A098` | `#546058` | Muted captions (`>= 5.2:1` contrast) |
| `primary` (Signal Jade) | `#63DCA6` | `#006947` | Live status, primary CTA fill, active icons |
| `on-primary` | `#003824` | `#FFFFFF` | Text/icon on primary button |
| `primary-soft` | `#142C23` | `#DCEFE6` | Active badge/chip background |
| `tertiary` (Amber) | `#FFB77D` | `#8D4B00` | Permission warnings, plaintext banners |
| `tertiary-soft` | `#2E2012` | `#FDF0DC` | Warning pill/banner background |
| `error` (Crimson) | `#FFB4AB` | `#B40B18` | Destructive/ignore accents |
| `error-solid` | `#93000B` | `#BF0715` | `ignore` tag button fill (white label, `>= 6.4:1` contrast) |
| `error-container` | `#351417` | `#FDE8E8` | Danger soft background |

## 3. Shape & Spacing Geometry
- **Base grid:** `4dp` (`16dp` horizontal page margin, `12dp` card rhythm, `8dp` min touch gap).
- **Concentric radii:** Outer bezel tray `20dp` -> inner core `16dp` (padding `4dp`); recessed well `12dp`; squircle app icon bezel `12dp`; compact chips/scope tabs `10dp–12dp`; primary CTAs & segmented bar `999dp` (pill).
- **Touch targets:** Minimum `48dp` height for primary CTAs, segmented tabs, permission buttons, scope selectors, search input, drawer headers, and tag chips.

## 4. Typography
- **Android (zero bundled font bloat):** Platform sans-serif with size-specific negative tracking on headlines (`-0.02em`), `fontFeatureSettings("tnum")` on counters/timestamps, and monospace for `NARU_KEY`, `v2.0 CORE` badges, and `Naru_Archive/` paths.
- **Web (`docs/index.html`, `docs/privacy.html`):** System sans + Korean system fallback (`Apple SD Gothic Neo`, `Malgun Gothic`, `Noto Sans KR`) with clean geometric tracking and monospace metadata tokens.

## 5. Motion & Haptics
- **Press detent (`ACTION_DOWN`):** Immediate scale `0.965f` in `90ms` (`cubic-bezier(0.2, 0, 0, 1)`), release in `160ms` (`cubic-bezier(0.23, 1, 0.32, 1)`). `stateListAnimator = null` eliminates flat rectangular Android shadow artifacts.
- **Drawer & tab transitions:** `180ms` fade/translate entry on tab change; `240ms` chevron rotation on drawer toggle.
- **Haptics:** Synchronized `VIRTUAL_KEY` on tactile pill presses and `CONFIRM` (API 30+) on tag commits / sync kick.
- **Reduced motion:** All animations respect `ValueAnimator.areAnimatorsEnabled()` (Android) and `@media (prefers-reduced-motion: reduce)` (Web).

## 6. Component Mapping
- `res/values/styles.xml`: `NaruTheme` (`DayNight.NoActionBar` — eliminates duplicate system title bar).
- `res/mipmap-anydpi-v26/ic_launcher.xml` + `res/drawable/ic_launcher_{background,foreground}.xml`: Pure-vector obsidian + Signal Jade adaptive icon.
- `NaruTheme.java`: Adaptive Day/Night token resolver, system-bar contrast sync, Double-Bezel card/well/button-in-button builders.
- `NaruIcons.java`: Pure-Canvas `1.5dp` stroke vector drawables (`ferry`, `sun`, `moon`, `shield`, `key`, `copy`, `refresh`, `import`, `folder`, `lock`, `bolt`, `search`, `close`, `chevron`, `arrowRight`, `pause`, `play`, and 8 tag glyphs).
- `NaruMotion.java`: Press detent, haptics, reduced-motion guard, tab enter, chevron rotate, card dismiss animation.

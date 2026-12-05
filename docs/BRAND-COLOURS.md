# Quantari brand colours (standard since 5 December 2026)

One palette for everything Quantari ships: the website (`frontend_v2`), the Lead Desk
(`nsw-ba-job-discovery-agent/lead-desk`), Theatre Sync (Android and iOS) and any new project.
Aditya asked on 5 December 2026 for the gold to go a few shades darker, with the crisp
crimson-flame look of the flames in the Quantari Solutions logo, and for the same theme to be
used everywhere the old gold appeared.

## Palette

| Token            | Hex       | Use                                                                |
|------------------|-----------|--------------------------------------------------------------------|
| background       | `#050508` | page background (unchanged)                                        |
| background-card  | `#0d0d16` | cards and panels (unchanged)                                       |
| primary          | `#d4961f` | main gold: buttons, links, active states (was `#f0c44c`)           |
| primary-light    | `#f2c45c` | the bright centre of a gradient, hover on gold (was `#ffe9a8`/`#ffe7a3`) |
| primary-dark     | `#b8731a` | deep ember: hover shade, focus rings, globe dots (was `#d4a017`)   |
| flame            | `#c2531f` | crimson flame: the ends of gradients, glows, ember tails (new; was `#c9860a` highlight) |
| secondary        | `#9a5a12` | dark ember accent (was `#b8860b`)                                  |
| intro gold       | `#cf8f24` | eyebrow text and glow colour in the animated intros (was `#e8b84a`) |
| warning          | `#d9883a` | Lead Desk warning badges (was `#f0a94c`)                           |

Translucent tints follow the same hexes: `rgba(212,150,31,…)` for primary (was 240,196,76),
`rgba(184,115,26,…)` for primary-dark (was 212,160,23), `rgba(207,143,36,…)` for intro gold
(was 232,184,74), `rgba(154,90,18,…)` for secondary (was 184,134,11).

## The flame gradient

Text and button gradients run crimson at the edges and bright gold in the middle, like a flame:

```
linear-gradient(90deg, #c2531f, #d4961f 22%, #f2c45c 55%, #d4961f 78%, #c2531f)   /* titles, buttons */
linear-gradient(120deg, #c2531f 0%, #d4961f 25%, #f2c45c 55%, #b8731a 100%)       /* website .gradient-text */
```

Dark text (`#14110a` or `#050508`) stays on gold surfaces. Contrast of the new primary on the
page background is about 7.9:1 and dark text on it about 7.3:1, so everything stays readable
(WCAG AA needs 4.5:1). The flame colour is for decoration only (gradient ends, glows, ember
sprites), never for body text on its own.

## Where each project keeps the tokens

- Website: `frontend_v2/src/app/globals.css` (`@theme`) and `frontend_v2/src/config/theme.ts`.
- Lead Desk: `nsw-ba-job-discovery-agent/lead-desk/app/globals.css`; the intro and login use the
  literals above in `components/intro-show.tsx` and `app/login/page.tsx`.
- Theatre Sync: `android/app/src/main/kotlin/com/theatresync/app/Theme.kt`,
  `ios/TheatreSync.swiftpm/Theme.swift`, the intro HTML files, `releases/sidestore.json` tint;
  the master copy lives in the quantari-solutions monorepo at `brand/BRAND-COLOURS.md`.

## Theatre Sync assets rebuilt in the new palette (6 Dec 2026)

- App icon (Android adaptive vector + iOS `AppIcon.png` + SideStore `releases/ios/icon.png`): play button and sound
  waves run `#F2C45C` → `#D4961F` → `#C2531F`, on `#050508` with a `#D4961F` glow.
- Live TV card pictures `intro_text.png` / `intro_bloom.png` (title glow `rgba(207,143,36)`) re-rendered from the new
  `loop.html`; the TV picture `signature_card_live.webp` re-rendered the same way (Android `res/raw`, iOS `Resources`).

## Deliberately not changed

- The daily brief email (`nsw-ba-job-discovery-agent/n8n-workflow/email-template.js` and the
  live Render Email nodes) keeps the old gold. Those nodes are not to be redeployed; recolouring
  the email is a separate decision for Aditya.
- The logo image files (`quantari-wordmark`, `quantari-cube`) are the source of the flame colours
  and are untouched.

# Default avatars: seed to mascot

Someone without a profile photo gets a mascot head generated from their `avatar_seed`, the 32 bytes that are already in every profile (`blake3("hop-avatar" || pubkey)`). Nothing new goes on the wire, so every Hop app and the website draw the same face for a person. Uploaded photos are not affected.

This page is the contract. The Kotlin generator is `android/app/src/main/java/social/hop/ui/avatar/MascotAvatarSpec.kt`, and the reference script `brand/tools/avatar_spec.py` writes [`avatar-test-vectors.json`](avatar-test-vectors.json): 20 seeds and their expected features. Both the app's `MascotAvatarSpecTest` and the website's implementation must pass those vectors. When you change a rule, bump `version`, regenerate the file and update both implementations together. Older apps keep showing the old geometric pattern (`AvatarSpec.kt`), and that's fine.

## Features

Read seed byte `bN` as an unsigned integer (0 to 255). An empty seed reads as 32 zero bytes.

| Feature | Rule | Values |
| --- | --- | --- |
| Colour pair | `b0 % 24` | the table below (background, head, accessory colour) |
| Eyes | `b1 % 6` | `dots`, `happy`, `wink`, `sleepy`, `wide`, `glance` |
| Mouth | `b2 % 6` | `smile`, `grin`, `o`, `tongue`, `smirk`, `cat` |
| Tilt | `b3 % 25 - 12` | -12 to 12 degrees, clockwise |
| Position | `b4 % 8` | 0 to 4 `centre`, 5 `peek_left`, 6 `peek_right`, 7 `low` |
| Cheeks | `b5 < 40` blush; `40 <= b5 < 64` freckles; otherwise | `blush`, `freckles`, `none` |
| Accessory | if `b6 % 3 == 0`: `b7 % 8`; otherwise `none` | `headphones`, `beanie`, `cap`, `glasses`, `sunglasses`, `flower`, `party_hat`, `bandana` |
| Face colour | ink `#111214` or paper `#FAF8F5`, whichever has the higher WCAG contrast on the head (ink wins a tie) | |

That gives 24 × 6 × 6 × 25 × 4 × 3 × 9 positions, colours and faces: thousands of distinct looks.

### Colour pairs

| # | Name | Background | Head | Accessory |
| --- | --- | --- | --- | --- |
| 0 | persimmon | `#FFE3D6` | `#FF5B2E` | `#111214` |
| 1 | tangerine | `#FFF1DC` | `#F59A23` | `#2A4D8F` |
| 2 | butter | `#FFF8D6` | `#EDB92E` | `#D94F30` |
| 3 | lime | `#F0F8DC` | `#93C23A` | `#3E5BA9` |
| 4 | mint | `#DDF5EA` | `#4CC38A` | `#3D2C8D` |
| 5 | teal | `#D5F0EE` | `#1F9E96` | `#FFC857` |
| 6 | sky | `#DCEEFF` | `#4A9FE8` | `#14213D` |
| 7 | ocean | `#DCE6F7` | `#2F5DA8` | `#FF8A5B` |
| 8 | indigo | `#E4E2FA` | `#5B54D6` | `#FFD166` |
| 9 | lilac | `#F0E6FA` | `#A57FE0` | `#2B2D42` |
| 10 | plum | `#F5E1EE` | `#8E3B78` | `#FFC2A8` |
| 11 | rose | `#FFE4EA` | `#F2708F` | `#3D2C8D` |
| 12 | coral | `#FFE6E0` | `#FF7F66` | `#1D4E89` |
| 13 | berry | `#FBDDE5` | `#C2185B` | `#FFE066` |
| 14 | forest | `#DFEEDF` | `#2E7D4F` | `#F4A259` |
| 15 | olive | `#EEF0D8` | `#8A9A3B` | `#6B2D5C` |
| 16 | sand | `#F7EFE4` | `#D2A57A` | `#2E6F95` |
| 17 | cocoa | `#F1E4DA` | `#7A4E35` | `#F6C453` |
| 18 | slate | `#E3E8EE` | `#5C6B7A` | `#FFC857` |
| 19 | ink | `#E9E7E3` | `#2B2D33` | `#FF5B2E` |
| 20 | stone | `#EEF1F5` | `#AEBBC9` | `#2B2D42` |
| 21 | peach | `#FFF0E6` | `#FF9F6E` | `#4B3F72` |
| 22 | aqua | `#E0F8FB` | `#33BFD3` | `#B23A2E` |
| 23 | cherry | `#FDE2E1` | `#D7263D` | `#FAF8F5` |

Checked by the test: the face is at least 4.5:1 on the head, the head at least 1.6:1 on its background, and the accessory at least 2:1 on the head.

## Drawing

Exact pixels don't have to match across platforms, but the proportions do. Units: `s` is the side of the avatar square, and `r` is the head radius, `0.34 s`.

- **Square:** fill with the background and clip to a rounded square with a 30% corner radius, plus a hairline rim (`rgba(17,18,20,0.08)`, 1 px; 0.5 px below 32 px).
- **Head centre** by position (`x, y` in `s`; the face's look `lx, ly` in `r`):
  `centre (0.5, 0.57)`, `peek_left (0.36, 0.6)` looking `+0.1`, `peek_right (0.64, 0.6)` looking `-0.1`, `low (0.5, 0.74)` looking `ly -0.08`.
- **Tilt:** rotate the head, face and accessory together about the head centre.
- **Face proportions (every Hop mascot face: avatars, poses, the Jam logo, the app icon).**
  From the face centre, in head radii, y down: eyes at `y = -0.2` (40% of the head's
  height), smile centred at `y ≈ +0.35` (about 67%), so there's a clear, open gap between
  them. The app icon uses the same proportions (`brand/tools/mascot_icon.py`: `eye_y -0.2`,
  smile ellipse centre `+0.2`, half-height `0.22`). In Kotlin the eye line is
  `FACE_EYE_Y` in `ui/mascot/MascotDraw.kt`; the Jam lane's `drawJam` should match.
- **Face centre** `f = head + (lx, ly) r`. With `glance` eyes, add `(0.07, -0.028) r`.
- **Eyes** at `f + (±0.3, -0.2) r` (40% of the head's height), radius `0.118 r`:
  - `dots`: filled circles.
  - `happy`: a `^`, a quadratic from `(-0.14, 0.05)` through control `(0, -0.17)` to `(0.14, 0.05)` (relative to the eye, in `r`), stroke `0.093 r`, round caps.
  - `wink`: left `dots`, right `happy`.
  - `sleepy`: the lower half of a circle of radius `0.13 r`, plus a thin lid arc above it.
  - `wide`: a ring (radius `0.183 r`, stroke `0.06 r`) with a pupil of radius `0.085 r`.
  - `glance`: `dots`, with the whole face shifted as above.
- **Mouth** (centre `x` is the face centre `x`):
  - `smile`: an arc of an ellipse whose bounding box is `0.5 r` wide and `0.38 r` tall, top at `f.y + 0.03 r`, from 20° to 160° (y down), stroke `0.114 r`, round caps. Its visible stroke is centred about `0.35 r` below the face centre (67% of the head's height).
  - `grin`: the lower half of an ellipse `0.46 r` × `0.42 r`, flat edge at `f.y + 0.19 r`, filled.
  - `o`: a filled oval `0.17 r` × `0.21 r` centred at `f + (0, 0.3 r)`.
  - `tongue`: `grin`, plus a pink (`#FF7A8A`) half-oval `0.2 r` × `0.24 r` at its lower right.
  - `smirk`: a quadratic from `(-0.2, 0.3)` through `(0.06, 0.42)` to `(0.22, 0.2)`, stroked.
  - `cat`: a `w`, two quadratics from `(-0.21, 0.25)` through `(-0.105, 0.45)` to `(0, 0.27)`, then through `(0.105, 0.45)` to `(0.21, 0.25)`.
- **Cheeks:** `blush` is two ovals `0.26 r` × `0.15 r` at `f + (±0.55, 0.18) r`, `#FF7A8A` at 55% opacity. `freckles` is three dots of radius `0.035 r` on each cheek near `f + (±0.52, 0.15) r`, in the face colour at 50%.
- **Accessories** (colour is the pair's accessory colour unless stated; `side` is +1, or -1 when the face looks left):
  - `headphones`: the Jam band, ink `#16171A` stroke `0.2 r` from the ears `(±0.92, -0.35) r` up to an apex at `(0, -1.25) r`, earbuds of radius `0.256 r` on both ears, and the persimmon dot `#FF5B2E` of radius `0.34 r` at the apex.
  - `beanie`: the head's top above `y = -0.5 r` (on a circle of radius `1.04 r`), a darker cuff `1.94 r` × `0.24 r` with its top at `y = -0.62 r`, and a pompom of radius `0.17 r` at `(0, -1.13) r`.
  - `cap`: the top above `y = -0.44 r`, a darker brim `1.27 r` × `0.15 r` with its top at `y = -0.53 r`, toward `side`, and a button on top.
  - `glasses`: rings of radius `0.21 r` (stroke `0.06 r`) round the eyes, joined by a bridge, in the face colour.
  - `sunglasses`: rounded lenses `0.46 r` × `0.3 r` in the face colour, replacing the eyes.
  - `flower`: five petals of radius `0.145 r` round a sunny `#FFC857` centre, at `(-0.56 × side, -0.68) r`.
  - `party_hat`: a cone from `(±0.42, -0.8) r` to a tip at `(0.08, -1.6) r`, with lighter stripes and a pompom.
  - `bandana`: a band across the forehead from `y = -0.72 r` to `y = -0.45 r` (clipped to the head), white dots, and a knot with two tails at `(0.94 × side, -0.56) r`.

**Small sizes:** below 32 px (dp in the app), draw the simplified face: eyes of radius `0.15 r` at `±0.32 r`, strokes `0.15 r`; `wide` and `glance` become `dots`; `tongue` becomes `grin`; `cat` and `smirk` become `smile`; no freckles; and **no accessory**. It must read at 24 px.

**Motion:** large avatars (64 px and up, such as a profile header) may blink twice every 8 s. Lists never blink. With reduced motion there's no blinking.

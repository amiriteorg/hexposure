# Graven brand

The mark is a cut stone: one line runs in from the edge, turns around the middle, and makes a G. It belongs to the same family as
Apostate, Gnostic, Demiurge, Hostile and Giteon: a few plain shapes in one ink. The owner gave it its form on 2 January 2027.

| Where | File |
|---|---|
| On light | `Mark.svg`, `Horizontal.svg` |
| On dark | `Mark-Bone.svg`, `Horizontal-Bone.svg` |
| 16 to 24 pixels | `Mark-Micro.svg`, `Mark-Micro-Bone.svg` |
| App icon | `Icon.svg` |
| Colours | `Colors.css` |

Keep a tenth of the mark's width clear on every side. Don't redraw it, turn it, stretch it, or change the spacing of the name.

**Two colours, and no third.** Bone `#F2EFEA` on ink `#0B0B0C`, or the other way round. What colour there is comes from the pictures
that people make: the ground behind the app takes a very dark tone of the picture on the screen. Red `#FF705C` is only for what went wrong.

**The letters** are Mona Sans by GitHub, under the SIL Open Font License. The app has the font as GitHub made it, with its licence next to it,
because the name "Mona" is reserved for the unchanged font.

**The mark moves** only when there is work. Then the line cuts itself in, from the outside to the middle, as far as the work really is. It never
turns, pulses or runs in a loop: a movement that says nothing is noise. `core/Mark.kt` has the geometry and `core/Tempo.kt` the pace.

The app has the same drawing in `ui/Stone.kt` and `res/drawable/`, and its colours in `ui/Theme.kt`.

Until January 2027 the app was called Hexposure. Some inner names stay, because changing them would break what people have:
the package `run.hexposure` (a new one would be a second app without your models and pictures), the header `X-Hexposure` between
the app and a computer, our ComfyUI nodes (`hexposure_nodes`), and the folder on computers that were set up before.

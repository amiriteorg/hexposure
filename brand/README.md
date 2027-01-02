# Graven brand

The mark is a stone with a figure cut into it: a head, and the light between the legs. It belongs to the same family as
Apostate, Gnostic, Demiurge, Hostile and Giteon: a few black shapes and one colour of its own.

| Where | File |
|---|---|
| On white | `Mark-Accent.svg`, `Horizontal-Accent.svg` |
| On black | `Mark-Reverse.svg`, `Horizontal-Reverse.svg` |
| One ink | `Mark-Black.svg`, `Mark-White.svg` |
| 16 to 32 pixels | `Mark-Micro.svg` |
| App icon | `Icon.svg` |
| Colours | `Colors.css` |

Keep a tenth of the mark's width clear on every side. Don't redraw it, stretch it, or change the spacing of the name.
The accent is for the head of the figure, and for the one thing on a screen that somebody should press. On white it has too
little contrast for small text (3.6 to 1), so there text takes `--graven-text-on-white`.

The app has the same drawing in `app/src/main/res/drawable/ic_front.xml` and its colours in `ui/Theme.kt`.

Until January 2027 the app was called Hexposure. Some inner names stay, because changing them would break what people have:
the package `run.hexposure` (a new one would be a second app without your models and pictures), the header `X-Hexposure` between
the app and a computer, our ComfyUI nodes (`hexposure_nodes`), and the folder on computers that were set up before.

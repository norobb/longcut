# Longcut design language: Fingerpost

Longcut is the opposite of a shortcut. The design comes from one real object: the fingerpost, the painted sign at a path junction. It points somewhere, names the place and says how long it takes. That is exactly what this app has to say.

## The five parts
| Part | On the trail | In the product |
|---|---|---|
| **Plate** | Sign with a pointed end | Route choice, next turn, primary action. The point always faces where you go. |
| **Post** | Holds the plates | Vertical line that carries the plates in route choice, history and onboarding. |
| **Blaze** | Paint mark on a tree or rock | Highlights on the route, progress marks, the three route kinds. |
| **Track** | The path on the map | Route line. Thick and solid where it is beautiful, thin where it is ordinary. |
| **Ground** | Terrain | Quiet map and surfaces. Never competes with a plate. |

A plate is used only for something that leads somewhere. Settings rows, dialogs and lists are plain ground. One screen has at most one group of plates.

## Signature moments
1. **The turn plate changes shape.** Its point morphs to the side you turn to: left, right, ahead. Readable from the corner of the eye without reading.
2. **Plates swing in.** When routes are ready, plates drop onto the post one after another and settle with a small swing (max 2.5°). The track draws itself at the same time.
3. **Blazes light up.** Passing a highlight paints its blaze solid.

Reduced motion: all three become a plain fade.

## Colour
| Token | Light | Dark | Use |
|---|---|---|---|
| `blaze` | `#FFCB1F` | `#FFCB1F` | Plates, main action. Always with `ink` text (contrast above 11:1). |
| `ink` | `#15181A` | `#F1F3EE` | Text, icons, track casing |
| `ground` | `#EDF0EA` | `#111412` | Background |
| `sheet` | `#FFFFFF` | `#1C201D` | Sheets, lists |
| `sheetHigh` | `#E0E5DC` | `#2A302B` | Fields, unselected plates |
| `post` | `#59615B` | `#A3ACA4` | Secondary text, post, outlines |
| `water` | `#1B6CA8` | `#7DB9E8` | Sea, rivers, info |
| `moss` | `#2C7548` | `#83C99A` | Forest, parks, done |
| `rowan` | `#BE2F26` | `#FF9A8E` | Off route, delete, danger |

Yellow is never used for text or thin lines on light ground. Wallpaper colours are an option in settings; the plates then follow the wallpaper, the shapes stay.

Route kinds differ by blaze shape first, colour second: **Scenic** = diamond, **Balanced** = two bars, **Direct** = single bar.

## Type
**National Park** (OFL), drawn from the routed wooden signs of the US National Park Service. Variable weight 200–800.
- Place names and times: 700–800, tight leading. Time is the largest thing on a plate.
- Body: 450, 16 sp or more. Labels: 600, sentence case.
- Tabular figures for times and distances. Scripts the font lacks fall back to the system font.
- Never all caps, never letter-spaced labels, never italics for decoration.

## Shape and space
- Plate: 6 dp corners, point depth = 0.28 × height. Sheets 20 dp on top. Fields and buttons 12 dp. Map controls 14 dp. No pills, no circles except the position dot, the compass and the speed limit, which copies the real road sign: the same colours day and night, a thin edge against the map, and it never changes when one is too fast.
- 4 dp grid. Screen margin 20 dp. Related 8, group 20, section 36.
- Touch targets 56 dp in navigation, 48 dp elsewhere.
- No shadows on ground. Plates and map controls carry one short, hard shadow (0/2/0, ink 18 %), like a sign on a post.

## Icons
2.5 dp stroke on 24 dp, round ends, as if cut with one router bit. Turn arrows are our own; other icons are Material Symbols Rounded at matching weight.

## Motion
Springs, no fixed durations. Plates: stiffness 380, damping 0.62. Sheets and lists: stiffness 700, damping 0.9. The map never bounces. Material 3 Expressive supplies the components and motion scheme underneath.

## Voice
Short, dry, on your side. Says what is there, never sells.
- “12 min longer. 2.1 km by the sea.” Not “Enjoy a breathtaking coastal experience!”
- Errors say what happened and what to do: “No map for this place yet. Download Hamburg, 118 MB.”
- No exclamation marks, no emoji, no “AI-powered”, no “seamless”, no “discover”.
- Every claim on a plate comes from the route data.

## What we do not do
Gradients, glows, glass, floating blobs, tinted icon tiles, cards in cards, eyebrow labels, status dots, stock illustrations, sparkles, purple. No screen that could belong to another app: cover the logo and it must still be Longcut.

Sources that shaped the rules: Swiss and German trail signs, [unslop](https://github.com/heydamir/unslop) by Damir Sokolovsky (CC BY 4.0), [Hallmark](https://github.com/Nutlope/hallmark).

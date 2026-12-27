# Third-party game assets

This file covers the borrowed gun models, range assets, and sounds. The camera model's notices are in [the model assets](vision/src/main/assets/models), and [DELIVERY.md](DELIVERY.md#dependency-notices) lists the libraries.

Every asset below is under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), which allows changes, redistribution and commercial use and does not require credit. The authors are credited anyway. Each licence was checked on the linked source page on 25 December 2026.

[`presentation/tools/import_guns.py`](presentation/tools/import_guns.py) rebuilds all of these files from the pinned sources.

## Gun models

**[Low Poly Animated Guns](https://opengameart.org/content/low-poly-animated-guns) by Quaternius.** The author's site lists the same pack as the [Animated Guns Pack](https://quaternius.com/packs/animatedguns.html). SHA-256 of `FPS Pack.zip`: `1af9e37e9852dea6bb5e1db8b93a057e067e740083a5ba48e6bb13fc8d19ccaf`.

| File in `presentation/src/main/assets/guns` | Source model |
|---|---|
| `smg.glb` | P90 |
| `pistol.glb` | Pistol |
| `revolver.glb` | Revolver |
| `rifle.glb` | Rifle |
| `shotgun.glb` | Shotgun |
| `sniper.glb` | SniperRifle |

Changes: converted from FBX to GLB with [FBX2glTF 0.13.1](https://github.com/godotengine/FBX2glTF/releases/tag/v0.13.1), split into rigid parts, scaled and positioned for the game camera, and recoloured to match the author's preview picture. The author's fire and reload movements were retimed to the game's 200 ms shot interval and 2 second reload. The movement of the whole gun during a reload, the rifle clip's approach and the loose shotgun shells were added.

`projector.glb` is this project's own work, made by `presentation/tools/generate_projector.py`.

## Virtual range

| File | Source pack |
|---|---|
| `training_bay.glb` (`presentation/src/main/assets/environments`) | [Ultimate Modular Sci-Fi Pack](https://quaternius.com/packs/ultimatemodularscifi.html) by Quaternius |
| `eye_drone.glb` (`presentation/src/main/assets/targets`) | [Sci-Fi Essentials Kit](https://quaternius.itch.io/sci-fi-essentials-kit) (Standard edition) by Quaternius |

The Training Bay uses selected walls, floor and roof tiles, and columns from Quaternius's [Ultimate Modular Sci-Fi Pack](https://quaternius.com/packs/ultimatemodularscifi.html), under CC0 1.0. The Eye Drone model, base-color texture, and Idle and Hit animations come from the free Standard edition of Quaternius's [Sci-Fi Essentials Kit](https://quaternius.itch.io/sci-fi-essentials-kit), also under CC0 1.0.

[`presentation/tools/import_range.py`](presentation/tools/import_range.py) rebuilds the two GLBs from the two extracted pack folders using Python and Pillow. It assembles the room into one vertex-colored mesh with baked face shading and embeds a 1024-pixel version of the drone's base-color texture.

## Gun sounds

The recordings were already trimmed into short cues by [zees-games/fc-weapons](https://github.com/zees-games/fc-weapons), used at commit `7a65054dcaecba700ac37989854effae0521d5b0`. Its [credits](https://github.com/zees-games/fc-weapons/blob/7a65054dcaecba700ac37989854effae0521d5b0/CREDITS.md) name the original recordings. Only cues that it lists as CC0 were taken.

| Files in `presentation/src/main/res/raw` | Original recording | Author |
|---|---|---|
| `fire_smg`, `fire_pistol`, `fire_revolver`, `fire_rifle`, `fire_shotgun`, `fire_sniper` | [The Free Firearm Sound Library](https://opengameart.org/content/the-free-firearm-sound-library) | Ben Jaszczak, Brian Nelson, Kevin Heras, Matthew Nanney |
| `mag_out`, `mag_in`, `mag_seat`, `charge_back`, `charge_forward`, `pistol_mag_out`, `pistol_mag_in`, `pistol_mag_seat`, `draw_rifle` | [AR15 Various Sounds](https://freesound.org/s/263513/) | wadaltmon |
| `slide_back`, `slide_forward` | [Sig Sauer P229 slide rack](https://freesound.org/s/442560/) | nikkolaus |
| `cylinder`, `cylinder_load` | [Remington 1875 cylinder turn](https://freesound.org/s/795318/) | Guy_Personface |
| `bolt_lift`, `bolt_back`, `bolt_forward`, `bolt_down` | [Mosin Nagant bolt cycle](https://freesound.org/s/370345/) | Zott820 |
| `pump_back`, `pump_forward` | [Remington 870 pump](https://freesound.org/s/755495/) | TotallyPhilip |
| `shell_one`, `shell_two`, `shell_three` | [SPAS 12 loaded with 3 shells](https://freesound.org/s/882671/) | serøutōnin--deprivəd |
| `draw_pistol`, `draw_rifle` | [Gun draw from a holster](https://freesound.org/s/239959/) | huddwink |

Changes: each `fire_` file mixes three fc-weapons layers of the same shot into one and shortens it to 0.55 seconds. The other files are unchanged copies of the fc-weapons cues.

`confirm.wav`, `impact.wav`, `pulse.wav` and `slide.wav` are this project's own work.

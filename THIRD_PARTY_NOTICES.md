# Third-party assets

This file covers the borrowed gun models, light, range, sounds and font. The person model's licences ship beside it in [the model assets](vision/src/main/assets/models), and [DELIVERY.md](DELIVERY.md#dependency-notices) lists the libraries.

Most assets are under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), which does not require credit. Five gun models are under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), which requires credit and a note of the changes, also in copies of the app. The Credits tab in Settings lists these assets and links to the sources. Keep both up to date. The licences of the guns and the light were checked on the linked pages on 27 December 2026, and those of the range and the sounds on 25 December 2026.

## Gun models

The models were already split into moving parts by [zees-games/fc-weapons](https://github.com/zees-games/fc-weapons), used at commit `7a65054dcaecba700ac37989854effae0521d5b0`.

| File in `presentation/src/main/assets/guns` | Original model | Author | Licence |
|---|---|---|---|
| `rifle.glb` | [High-poly AK-47](https://opengameart.org/content/high-poly-ak-47) | Lamoot | CC0 1.0 |
| `carbine.glb` | [Classic M4](https://sketchfab.com/3d-models/classic-m4-31a6d8c46eae4750bcf3458dee2d4b45) | SpatialNeglect | CC BY 4.0 |
| `smg.glb` | [MP5 Submachine Gun](https://sketchfab.com/3d-models/mp5-submachine-gun-a73b61932a0e4eecb5db5c63c158aa24) | Rotuma | CC BY 4.0 |
| `pistol.glb` | [Service Pistol](https://polyhaven.com/a/service_pistol) | Mateusz Sadek, Poly Haven | CC0 1.0 |
| `revolver.glb` | [Monster Hunter's .666 Cal Revolver](https://sketchfab.com/3d-models/monster-hunters-666-cal-revolver-7c374cf2cf0a434eb6428bef6a6b495b) | SpatialNeglect (Mateusz Woliński) | CC BY 4.0 |
| `shotgun.glb` | [Remington 870 Police Magnum 12 Gauge Shotgun](https://sketchfab.com/3d-models/remington-870-police-magnum-12-gauge-shotgun-eea11de7e9d24b6683962b8388c319eb) | 8sianDude | CC BY 4.0 |
| `sniper.glb` | [FN SPR A3G](https://sketchfab.com/3d-models/fn-spr-a3g-9931c4b26dab4a878cdff7989731d25b) | 8sianDude | CC BY 4.0 |

Changes by fc-weapons: scaled the models, cut magazines, bolts and pumps into parts of their own, added iron sights, repainted the carbine black and the shotgun's stock as walnut, and added wear to the textures.

Changes by this project: smaller textures combined into one sheet per gun, darker metal on two guns, makers' names removed from the shotgun and the sniper rifle, and new fire and reload movements, shells, rounds and mounting points. [`presentation/tools/import_guns.py`](presentation/tools/import_guns.py) rebuilds the files from the pinned sources.

The rifle uses retuned roughness, metallic and baked occlusion channels and strengthened detail in the source tangent-space normal map. Its mesh and animations are the same.

The sights and muzzle devices are fc-weapons' own work under CC0 1.0: `suppressor.glb`, `compensator.glb`, `red_dot.glb`, `holo.glb` and `prism_3x.glb` in `presentation/src/main/assets/attachments`. Their textures were made smaller and darker.

This project's own work:

- The patterns in `assets/skins/`, made by `presentation/tools/make_skins.py`. The painted sheets in its gun folders also contain the textures of the gun, so the gun's credit applies to them.
- The small pictures `*.webp` in `assets/guns/` and `assets/attachments/`, which show the models above.

## Grenades

The pictures in `assets/grenades/` show the frag, flash and smoke grenade models of [zees-games/fc-weapons](https://github.com/zees-games/fc-weapons), at the commit named above. The models are fc-weapons' own work under CC0 1.0 and are not in the app.

| File in `app/src/main/res/raw` | Original recording | Author |
|---|---|---|
| `grenade_frag.ogg` | [Explosions](https://opengameart.org/content/explosions-4) | EZduzziteh |
| `grenade_flash.ogg` | [Flash bang sound](https://opengameart.org/content/flash-bang-sound) | teeeece |
| `grenade_smoke.ogg` | [Steam release sounds](https://opengameart.org/content/steam-release-sounds) | bart |

The recordings are CC0 1.0, trimmed by fc-weapons and not changed here. `grenade_beep.ogg` and `grenade_ring.ogg` are this project's own work. [`presentation/tools/import_grenades.py`](presentation/tools/import_grenades.py) draws the pictures and rebuilds the sounds from the pinned sources.

## Light

`studio.bin` in `presentation/src/main/assets/light` holds the reflections of [Studio Small 09](https://polyhaven.com/a/studio_small_09) by Sergej Majboroda, Poly Haven, CC0 1.0. `presentation/tools/make_light.py` converts it.

## Virtual range

The Training Bay also includes recoloured computer terminals and crates from the [Quaternius Modular Sci-Fi MegaKit Standard](https://quaternius.itch.io/modular-sci-fi-megakit) under CC0 1.0.

| File | Source pack |
|---|---|
| `training_bay.glb` (`presentation/src/main/assets/environments`) | [Ultimate Modular Sci-Fi Pack](https://quaternius.com/packs/ultimatemodularscifi.html) by Quaternius |
| `eye_drone.glb` (`presentation/src/main/assets/targets`) | [Sci-Fi Essentials Kit](https://quaternius.itch.io/sci-fi-essentials-kit) (Standard edition) by Quaternius |

The Training Bay uses selected walls, floor and roof tiles, and columns from Quaternius's [Ultimate Modular Sci-Fi Pack](https://quaternius.com/packs/ultimatemodularscifi.html), under CC0 1.0. The Eye Drone model, base-color texture, and Idle and Hit animations come from the free Standard edition of Quaternius's [Sci-Fi Essentials Kit](https://quaternius.itch.io/sci-fi-essentials-kit), also under CC0 1.0.

The Training Bay vertex colours include baked overhead light pools, darker seams, and a brighter target lane.

[`presentation/tools/import_range.py`](presentation/tools/import_range.py) rebuilds the two GLBs from the two extracted pack folders using Python and Pillow. It assembles the room into one vertex-colored mesh with baked face shading and embeds a 1024-pixel version of the drone's base-color texture.

## Gun sounds

The recordings were already trimmed into short cues by [zees-games/fc-weapons](https://github.com/zees-games/fc-weapons), at the commit named above. Its [credits](https://github.com/zees-games/fc-weapons/blob/7a65054dcaecba700ac37989854effae0521d5b0/CREDITS.md) name the original recordings. Only cues that it lists as CC0 were taken.

| Files in `presentation/src/main/res/raw` | Original recording | Author |
|---|---|---|
| `fire_smg`, `fire_pistol`, `fire_revolver`, `fire_rifle`, `fire_shotgun`, `fire_sniper` | [The Free Firearm Sound Library](https://opengameart.org/content/the-free-firearm-sound-library) | Ben Jaszczak, Brian Nelson, Kevin Heras, Matthew Nanney |
| `mag_out`, `mag_in`, `mag_seat`, `charge_back`, `charge_forward`, `pistol_mag_out`, `pistol_mag_in`, `pistol_mag_seat`, `draw_rifle` | [AR15 Various Sounds](https://freesound.org/s/263513/) | wadaltmon |
| `slide_back`, `slide_forward` | [Sig Sauer P229 slide rack](https://freesound.org/s/442560/) | nikkolaus |
| `cylinder`, `cylinder_load` | [Remington 1875 cylinder turn](https://freesound.org/s/795318/) | Guy_Personface |
| `bolt_lift`, `bolt_back`, `bolt_forward`, `bolt_down` | [Mosin Nagant bolt cycle](https://freesound.org/s/370345/) | Zott820 |
| `pump_back`, `pump_forward` | [Remington 870 pump](https://freesound.org/s/755495/) | TotallyPhilip |
| `shell_one` | [SPAS 12 loaded with 3 shells](https://freesound.org/s/882671/) | serøutōnin--deprivəd |
| `draw_pistol`, `draw_rifle` | [Gun draw from a holster](https://freesound.org/s/239959/) | huddwink |

The standard firing cues are unchanged copies of the pinned fc-weapons `body_1.ogg` layer for each gun. `fire_carbine.ogg` uses the Carbine layer, credited to [Michel Baradari](https://opengameart.org/content/chaingun-pistol-rifle-shotgun-shots) under [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/). The other six layers retain the Free Firearm Sound Library credits above.

The suppressed cues use the following CC0 Freesound clips, converted from the published high-quality previews with FFmpeg. The pistol clip skips its initial silence. The SMG clip uses the first report with a short end fade.

| File | Source |
|---|---|
| `fire_silenced.ogg` | [Gun Silencer shot by Sess8it](https://freesound.org/people/Sess8it/sounds/532286/) |
| `fire_suppressed_rifle.ogg` | [Assault rifle suppressor gunshot by SubwaySandwitch420](https://freesound.org/people/SubwaySandwitch420/sounds/539141/) |
| `fire_suppressed_carbine.ogg` | [Silenced Gunshot 3 by morganpurkis](https://freesound.org/people/morganpurkis/sounds/381569/) |
| `fire_suppressed_smg.ogg` | [Silenced Submachine gun by Kodack](https://freesound.org/people/Kodack/sounds/257364/) |
| `fire_suppressed_revolver.ogg` | [Silenced Gunshot 2 by morganpurkis](https://freesound.org/people/morganpurkis/sounds/380185/) |
| `fire_suppressed_sniper.ogg` | [Sniper Shot Muffled by qubodup](https://freesound.org/people/qubodup/sounds/815477/) |

`confirm.wav` and `impact.wav` are this project's own work.

## Soundtrack

Music by [Scott Buckley](https://www.scottbuckley.com.au/library/), released under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The game uses excerpts converted to stereo Ogg Vorbis with FFmpeg.

| Packaged file | Original track | Edits |
|---|---|---|
| `music_home.ogg` | Machina | Excerpt with an overlap at the loop seam |
| `music_lobby.ogg` | Decoherence | Excerpt with a loop overlap and level adjustment |
| `music_loading.ogg` | Nightfall | Short excerpt with entry and exit fades |
| `music_credits.ogg` | Petrichor | Excerpt with a loop overlap and level adjustment |

`presentation/tools/import_soundtrack.py` rebuilds the cues from the supplied originals in the ignored `presentation/tools/music-source/` directory.

## Font

`dm_sans.ttf` is [DM Sans](https://github.com/googlefonts/dm-fonts), copyright 2014 The DM Sans Project Authors, under the [SIL Open Font License 1.1](https://openfontlicense.org).

package dev.cameramatch.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsCredits(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            for (section in creditSections) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(section.title, Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, color = AltPalette.WarmOffWhite)
                    HorizontalDivider(color = AltPalette.WarmBorder)
                    section.note?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = AltPalette.SoftInkMuted)
                    }
                    for (credit in section.items) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(buildAnnotatedString {
                                withLink(LinkAnnotation.Url(
                                    credit.url,
                                    styles = TextLinkStyles(style = SpanStyle(color = AltPalette.ChampagneGold)),
                                )) { append(credit.title) }
                            }, style = MaterialTheme.typography.bodyLarge)
                            Text(credit.detail, style = MaterialTheme.typography.bodySmall,
                                color = AltPalette.SoftInkMuted)
                        }
                    }
                }
            }
        }
    }
}

private data class Credit(val title: String, val detail: String, val url: String)
private data class CreditSection(val title: String, val items: List<Credit>, val note: String? = null)


// Keep these entries in sync with THIRD_PARTY_NOTICES.md and DELIVERY.md.
private val creditSections = listOf(
    CreditSection("Models, environments and lighting", listOf(
        Credit("High-poly AK-47", "Lamoot / CC0 1.0", "https://opengameart.org/content/high-poly-ak-47"),
        Credit("Classic M4", "SpatialNeglect / CC BY 4.0", "https://sketchfab.com/3d-models/classic-m4-31a6d8c46eae4750bcf3458dee2d4b45"),
        Credit("MP5 Submachine Gun", "Rotuma / CC BY 4.0", "https://sketchfab.com/3d-models/mp5-submachine-gun-a73b61932a0e4eecb5db5c63c158aa24"),
        Credit("Service Pistol", "Mateusz Sadek, Poly Haven / CC0 1.0", "https://polyhaven.com/a/service_pistol"),
        Credit("Monster Hunter's .666 Cal Revolver", "SpatialNeglect (Mateusz Woliński) / CC BY 4.0", "https://sketchfab.com/3d-models/monster-hunters-666-cal-revolver-7c374cf2cf0a434eb6428bef6a6b495b"),
        Credit("Remington 870 Police Magnum 12 Gauge Shotgun", "8sianDude / CC BY 4.0", "https://sketchfab.com/3d-models/remington-870-police-magnum-12-gauge-shotgun-eea11de7e9d24b6683962b8388c319eb"),
        Credit("FN SPR A3G", "8sianDude / CC BY 4.0", "https://sketchfab.com/3d-models/fn-spr-a3g-9931c4b26dab4a878cdff7989731d25b"),
        Credit("Weapon parts, optics and muzzle devices", "zees-games / fc-weapons / CC0 1.0", "https://github.com/zees-games/fc-weapons/tree/7a65054dcaecba700ac37989854effae0521d5b0"),
        Credit("Frag, flash and smoke grenades", "zees-games / fc-weapons / CC0 1.0. Shown as pictures.", "https://github.com/zees-games/fc-weapons/tree/7a65054dcaecba700ac37989854effae0521d5b0"),
        Credit("Ultimate Modular Sci-Fi Pack", "Quaternius / CC0 1.0", "https://quaternius.com/packs/ultimatemodularscifi.html"),
        Credit("Sci-Fi Essentials Kit", "Quaternius / CC0 1.0", "https://quaternius.itch.io/sci-fi-essentials-kit"),
        Credit("Studio Small 09", "Sergej Majboroda, Poly Haven / CC0 1.0", "https://polyhaven.com/a/studio_small_09"),
    ), "Weapon models were scaled, split into moving parts and retextured. ALT REALITY optimized textures and added animations and attachment points. Range assets were adapted for the Training Bay."),
    CreditSection("Sound effects", listOf(
        Credit("Carbine firing cue", "Michel Baradari, via fc-weapons / CC BY 3.0", "https://opengameart.org/content/chaingun-pistol-rifle-shotgun-shots"),
        Credit("The Free Firearm Sound Library", "Ben Jaszczak, Brian Nelson, Kevin Heras, Matthew Nanney / CC0 1.0", "https://opengameart.org/content/the-free-firearm-sound-library"),
        Credit("AR15 Various Sounds", "wadaltmon / CC0 1.0", "https://freesound.org/s/263513/"),
        Credit("Sig Sauer P229 slide rack", "nikkolaus / CC0 1.0", "https://freesound.org/s/442560/"),
        Credit("Remington 1875 cylinder turn", "Guy_Personface / CC0 1.0", "https://freesound.org/s/795318/"),
        Credit("Mosin Nagant bolt cycle", "Zott820 / CC0 1.0", "https://freesound.org/s/370345/"),
        Credit("Remington 870 pump", "TotallyPhilip / CC0 1.0", "https://freesound.org/s/755495/"),
        Credit("SPAS 12 loaded with 3 shells", "serøutōnin--deprivəd / CC0 1.0", "https://freesound.org/s/882671/"),
        Credit("Gun draw from a holster", "huddwink / CC0 1.0", "https://freesound.org/s/239959/"),
        Credit("Gun Silencer shot", "Sess8it / CC0 1.0", "https://freesound.org/people/Sess8it/sounds/532286/"),
        Credit("Assault rifle suppressor gunshot", "SubwaySandwitch420 / CC0 1.0", "https://freesound.org/people/SubwaySandwitch420/sounds/539141/"),
        Credit("Silenced Gunshot 3", "morganpurkis / CC0 1.0", "https://freesound.org/people/morganpurkis/sounds/381569/"),
        Credit("Silenced Submachine gun", "Kodack / CC0 1.0", "https://freesound.org/people/Kodack/sounds/257364/"),
        Credit("Silenced Gunshot 2", "morganpurkis / CC0 1.0", "https://freesound.org/people/morganpurkis/sounds/380185/"),
        Credit("Sniper Shot Muffled", "qubodup / CC0 1.0", "https://freesound.org/people/qubodup/sounds/815477/"),
        Credit("Explosions", "EZduzziteh / CC0 1.0", "https://opengameart.org/content/explosions-4"),
        Credit("Flash bang sound", "teeeece / CC0 1.0", "https://opengameart.org/content/flash-bang-sound"),
        Credit("Steam release sounds", "bart / CC0 1.0", "https://opengameart.org/content/steam-release-sounds"),
    ), "fc-weapons trimmed the standard and handling cues. ALT REALITY converted the suppressed cues to Ogg and trimmed the pistol and SMG clips."),
    CreditSection("Soundtrack", listOf(
        Credit("Machina · Decoherence · Nightfall · Petrichor", "Music by Scott Buckley / CC BY 4.0",
            "https://www.scottbuckley.com.au/library/"),
        Credit("Creative Commons Attribution 4.0", "The game uses trimmed, converted and looped excerpts.",
            "https://creativecommons.org/licenses/by/4.0/"),
    )),
    CreditSection("Typography", listOf(
        Credit("DM Sans", "The DM Sans Project Authors / SIL Open Font License 1.1", "https://github.com/googlefonts/dm-fonts"),
    )),
    CreditSection("Vision and runtime libraries", listOf(
        Credit("RTMDet", "OpenMMLab / Apache 2.0", "https://github.com/open-mmlab/mmdetection"),
        Credit("NCNN", "Tencent / BSD 3-Clause", "https://github.com/Tencent/ncnn"),
        Credit("AndroidX Activity, Compose, CameraX and DataStore", "Android Open Source Project / Apache 2.0", "https://developer.android.com/jetpack/androidx"),
        Credit("Kotlin and kotlinx.coroutines", "JetBrains / Apache 2.0", "https://github.com/JetBrains/kotlin"),
        Credit("Filament and gltfio", "Google / Apache 2.0", "https://github.com/google/filament"),
        Credit("Protocol Buffers Java Lite", "Google / BSD 3-Clause", "https://github.com/protocolbuffers/protobuf"),
        Credit("ZXing", "ZXing contributors / Apache 2.0", "https://github.com/zxing/zxing"),
        Credit("Bouncy Castle", "Legion of the Bouncy Castle / Bouncy Castle Licence", "https://www.bouncycastle.org/licence.html"),
    )),
    CreditSection("Notices", listOf(
        Credit("Third-party asset notices", "Sources, changes and license links", "https://github.com/ojasJO/Schutzstaffel/blob/main/THIRD_PARTY_NOTICES.md"),
        Credit("Dependency notices", "Software and model licenses", "https://github.com/ojasJO/Schutzstaffel/blob/main/DELIVERY.md#dependency-notices"),
    )),
)

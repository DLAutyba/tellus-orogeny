# Tellus Orogeny

Realistic terrain generation for **Minecraft 1.21.1 / NeoForge**: continents, mountain belts, plateaus,
rivers with real hydrology, and caves. Successor to Orogeny.

> Status: early development (0.1.0). The terrain is ported from Orogeny 1.21.0; the new hydrology,
> climate and caves are in progress. See [DESIGN.md](DESIGN.md) (in Russian) for the plan.

## Features (current)

- World height −144 … 704
- Five world presets: Standard, Highlands, Meadows (Quiet Valleys), Drylands, North
- Custom biomes: deserts, prairie, alpine meadow, tropical coast, blossom forest, dry steppe
- Gorge bridges and cliff vines

Only for new worlds. Optional compatibility targets: C2ME, Distant Horizons, Voxy/Roxy.

## Building

Requires JDK 21.

```
gradlew build        # jar in build/libs
gradlew runClient    # start the game with the mod
```

## Credits

- Terrain ideas and data from Orogeny (same author).
- Architecture inspired by the analysis of [StrataFront](https://github.com/lenentwin/StrataFront) by
  **lenentwin** (MPL-2.0). Tellus Orogeny does not contain StrataFront code. All rights to StrataFront
  belong to its author.

## License

[MIT](LICENSE). Contains template files from the NeoForge MDK, MIT, see
[TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt). The Gradle wrapper is Apache-2.0.

Minecraft is a trademark of Mojang AB. This project is not affiliated with Mojang or Microsoft.

# Tellus Orogeny

Realistic terrain generation for **Minecraft 1.21.1 / NeoForge**: continents, mountain belts, plateaus,
rivers with real hydrology, and caves. Successor to Orogeny.

> Status: early development (0.4.0). Its own terrain engine: tectonic plates, mountain belts,
> plateaus, rivers, lakes and deltas. Climate and caves are in progress. See [DESIGN.md](DESIGN.md)
> (in Russian) for the plan.

## Features (current)

- World height −144 … 704
- One world type, **Tellus Orogeny**, with a settings screen (Customize): presets (Standard,
  Archipelago, Supercontinent, Highlands, Plains), sliders for plate size, land share, coasts and
  relief heights, and a live map of the world for its seed
- Optional pregeneration of the chunks around spawn, in the background after the first start
- Rivers with meanders, waterfalls, lakes, estuaries, river mouths with sand bars, and rare deltas
- Cliff vines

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

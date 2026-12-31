# Tellus Orogeny

[![Build](https://github.com/DLAutyba/tellus-orogeny/actions/workflows/build.yml/badge.svg)](https://github.com/DLAutyba/tellus-orogeny/actions/workflows/build.yml)

Realistic terrain generation for **Minecraft 1.21.1 / NeoForge**: continents, mountain belts, plateaus,
and rivers with real hydrology. Successor to DLAutyba's earlier mod Orogeny.

> Status: early development (0.8.27). Its own terrain engine: tectonic plates, mountain belts,
> lowlands, plateaus, rivers, brooks, lakes, climate and biomes. Caves of several kinds run from the mountain slopes down to the bottom of the world. See [DESIGN.md](DESIGN.md)
> (in Russian) for the plan.

![A river through the desert with acacias along it (0.8.6.8)](docs/images/0.8.6.8-desert-river.jpg)

![A waterfall in a gorge (0.8.6.8)](docs/images/0.8.6.8-waterfall.jpg)

![Caves: lush, crystal, badlands, marble, pillars, glow-worms (0.8.26)](docs/images/0.8.26-caves.jpg)

![One world from above: heights and rivers, humidity and wind, currents, biomes (0.8.6.3, labels in Russian)](docs/images/0.8.6.3-maps.jpg)

## Features (current)

- World height −144 … 704
- One world type, **Tellus Orogeny**, with a settings screen (Customize): presets (Standard,
  Tall, Highlands, Archipelago, Big continents, Plains), sliders for plate size, land share, coasts and
  relief heights, and a live map of the world for its seed
- Climate with a map of winds from the seed: wet coasts where the wind comes in, dry land behind ranges and in the middle of continents; more than 50 biomes, height belts on mountains, snow that ends in patches
- Large landforms first: lowlands at the foot of mountain belts, high plains between ranges, broad valleys
  through the mountains, plateaus with cut-up edges
- Mountain ranges with side ranges, spurs and branching valleys that run out into foothills; every world is
  random, no real elevation data is used
- Erosion in the mountains only: couloirs that branch down the slopes, fans and scree at their feet
- A net of small streams that follows the climate and the relief: springs, brooks in their own small valleys,
  dry beds in deserts
- Optional pregeneration of the chunks around spawn, in the background after the first start
- Rivers that keep their level in lowlands and come down in short rapids, with banks that depend on the
  place: high in dry country, level with the grass or flooded in wet lowlands
- Rivers with meanders, waterfalls, lakes, estuaries, river mouths with sand bars, and rare deltas
- Caves of many kinds down to the bottom of the world: underground rivers with falls, sinkholes with a lake, gorges, chasms, halls with pillars, crystal, lush, dripstone, dark, ice, volcanic,
  marble, salt and glow-worm caves; near the surface they follow the land above. Ore everywhere, richer by land
- Cliff vines

Only for new worlds. Optional compatibility targets: C2ME, Distant Horizons (3.5.0+ gets its distance straight from the engine), Voxy/Roxy.

## Download

Jars are in [Releases](https://github.com/DLAutyba/tellus-orogeny/releases) and on
[CurseForge](https://www.curseforge.com/minecraft/mc-mods/tellus-orogeny) (the page opens once its moderators have approved it). You need Minecraft 1.21.1 with
NeoForge 21.1.72 or newer: put the jar into `mods`, create a new world and choose the world type
**Tellus Orogeny**.

| | Minimum | Better |
|---|---|---|
| Memory for the game | 2048 MB | 6128 MB |
| Processor | 4 cores at about 4 GHz (2 cores work too, but are no longer tested) | more cores: chunks are made in parallel with C2ME |
| View distance | up to 16 chunks | 32 chunks need the 6 GB: the world is 848 blocks high |

## How it developed

| Version | What changed |
|---|---|
| 0.8.10 | Rivers up close, part two: winding steep brooks, broader falls, rock under turf, mouths that reach the sea |
| 0.8.9 | Rivers up close: beds by country, current and rock, brooks of varying depth, banks that differ from side to side, soft springs |
| 0.8.8.5 | The map on the settings screen comes up about three times as fast, piece by piece |
| 0.8.8.4 | The settings screen no longer crashes the game when a wet meadow is on the map |
| 0.8.8.3 | The generator works out new country 17–26 % faster; the geographer's page no longer slows the game; the land is the same |
| 0.8.8.2 | The first chunk in new country costs about 25 % less, closed worlds leave the memory; the land is the same |
| 0.8.8.1 | Swamps that come from rain and lie on level ground at any height, with pools and a belt of wet meadow; an uneven sea floor; rivers with fewer straight reaches |
| 0.8.8 | Trees in four ages and sixteen shapes each, softer wood edges, willows in swamps, the geographer's page (key N) with names of places, colours of the menu |
| 0.8.7 | Own trees: tall spruces, crooked pines on rock, willows by the water, lone old oaks, dead trees in the steppe |
| 0.8.6.16 | Scree cones under high walls; lone table mountains, domes and rock towers; high plains cut by side valleys, passes through the ranges |
| 0.8.6.15 | Cliffs with real ledges, joints and weathered rock; ranges run in chains along the plate edges; new settings screen with tabs |
| 0.8.6.14 | Rock layers thin out as wedges instead of ending in a line; no slabs in the air, far fewer needles |
| 0.8.6.13 | Three characters of mountains (walls, rounded, ridges), a tall world up to y 2031 |
| 0.8.6.12 | Foothills in front of the ranges, broader mountains with the same peaks |
| 0.8.6.11 | One water colour above and below falls; ragged edge of badlands; glades around cherry groves; broad fields of snow and rock on bare heights |
| 0.8.6.10 | New meadow steppe between yellow and green grass; neighbouring biomes reach further into each other |
| 0.8.6.9 | Lake floors in belts by depth, calmer river beds; neighbouring biomes blend into each other; a little more grass on flat land |
| 0.8.6.8 | Waterfalls stand between rocks, do not freeze over and do not spill; sparse acacias along desert rivers; wind turns along mountain ranges and blows in from the sea |
| 0.8.6.7 | Steep brooks fall in two to four clean sheets with long pools between them; no lump of water beside wide falls |
| 0.8.6.6 | Steep brooks cut small gorges and come down in cascades with pools between them; rivers are fed by melting snow and glaciers |
| 0.8.6.5 | Rounder and wider pools below waterfalls, each edge uneven in its own way; moss, vines and dripstone in river caves, whose fallen roofs have ragged edges; stony mossy banks by steep brooks; beds of mixed blocks; flooded swamps |
| 0.8.6.4 | Water slides down in eighths before every step; sheer waterfalls with bare rock below them; springs out of a rock face; rivers that pass under small hills; no round bumps on slopes; wind carries moisture far inland; a memory leak is fixed and maps are tidied while you play |
| 0.8.6.3 | Wide rivers fall as one sheet; steep reaches come down in small falls with pools between them; some brooks begin in a pond fed by a spring among mossy rocks; more winding rivers; lakes moisten the country down the wind; clearer rainy and dry regions |
| 0.8.6.2 | Cliffs by waterfalls lie in layers, with ledges and overhangs; the colour of rivers changes gently; brooks begin as springs, not as ponds; no lone blocks in the water |
| 0.8.6.1 | Volcanic islands slope down into the sea instead of ending in a wall; no straight walls at the foot of mountains; the mod's plants no longer grow in ordinary worlds |
| 0.8.6 | Rivers have strength: it shapes their beds, and the current carries boats, items and swimmers; five kinds of river water from jungle to mountains; the wind carries warmth as well as rain; softer borders between biomes; broken rock beside waterfalls |
| 0.8.5 | Rivers as smooth, even ribbons in three kinds of valleys, wider brooks, no trees or cane crowding the water, cleaner biome borders and slopes |
| 0.8.4 | Wind, rain, relief and sand work together: rain shadows, woods on the shady side of hills, dunes across the wind, a snow line that follows the rain |
| 0.8.3 | A river is one clean ribbon of water: nothing stands or lies across it, and its bed is of one tone |
| 0.8.2 | River valleys from barely there to deep ones with terraces, by water, slope, rock and age of the land; water comes down little by little; green strips along desert rivers; a new semi-desert |
| 0.8.1 | Rivers wind again on wide plains, with point bars and old arms; no more kerbs along the banks; tundra, steppe and semi-desert each look their own |
| 0.8.0 | Three biomes of its own between the others: tundra, steppe and semi-desert; half as much lasting snow; woods thin out at their edges |
| 0.7.10 | Layers of rock run through the mountains, tilted and folded: hard ones stand out as ledges with snow and grass; softer walls with spurs and cracks instead of straight stripes |
| 0.7.9 | Lava lakes in craters have a ragged shore and a dark cracked crust; no snow or trees beside the lava |
| 0.7.8 | Water on the new mountains: twice as many lakes where ice once lay, more waterfalls from hanging valleys, ice on lakes by cold (whole lakes or only the shore), narrower dry beds |
| 0.7.7 | Mountains of different kinds: sharp crests with peaks and passes, hollows and broad valleys left by glaciers, moraines, volcanoes behind plate edges, tilted blocks |
| 0.7.6 | Climate with winds: air takes water up over the sea and loses it over land and on slopes; greener land around lakes; one snow line that rises with the warmth, its edge breaks up into patches |
| 0.7.5 | Coming into a new region is two to three times faster: threads share the work instead of doing it all over; the land is the same as in 0.7.4 |
| 0.7.4 | Erosion in the mountains: branching couloirs, rain drops that carry rock down, fans and scree at the foot, hard and soft rock, a character of its own for every massif |
| 0.7.3 | Shores in belts: wet edge, bare soil, grass, with colours that suit the biome; calm river beds and bars that slope under the water; the map in the world settings shows tectonic plates, moves and zooms; faster generation |
| 0.7.2 | No more rock walls around waterfalls: grassy slopes, rock only by the water; chains of small falls down a hillside; open water above and below a fall in snow; the place decides where falls are |
| 0.7.1 | Waterfalls of three kinds chosen by chance: one sheet of water, uneven ledges or a slope of rock; wide ones bend only a little; broken cliffs beside them |
| 0.7.0 | Rivers in grassy hollows with patches of bare soil; big rivers wider in their bends, with bars of pebbles and sand inside them and smoother turns |
| 0.6.10 | Brooks begin level with the slope, some in a small grotto; plateau sides differ from long rises to ledges and cliffs; ragged biome borders; no vanilla springs in cliffs; winding deltas that branch; sand on a third of the coast |
| 0.6.9 | New mod id `tellus_orogeny` (was `tellus`), so the mod can be installed next to other mods; the same seeds give the same terrain, worlds of older versions do not open |
| 0.6.8 | River banks by place: level with the water in green country, undercut on outer bends and in dry country; bank blocks and plants by biome, fallen trunks and boulders, dry beds of different age |
| 0.6.7 | Ragged river edges, livelier brooks, banks of changing height; in cool country some lakes are meltwater among drowned hills |
| 0.6.6 | Dry beds only where it is hot, salt flats are rare, clean shores on big lakes, brooks no longer run on dams, damp soil by the water, bigger plates |
| 0.6.5 | Rivers wind as real ones do, with bends about ten widths long where the valley has room; climate is averaged over 384-block squares |
| 0.6.4 | Mountains are ranges with side ranges, spurs and foothills; rivers reach the sea, some lakes in dry country have no outlet; new worlds begin on dry land |
| 0.6.3 | Rivers follow the valley floor; a lake stands at the lowest gap of its own shore instead of behind a built-up bank |
| 0.6.2 | Old mountains are long parallel ridges with spurs, rift lakes come in chains; satellite-style world render tool |
| 0.6.1 | Mountain lake shores after real photos; level ground under villages, no buildings in lakes, whole ice on snowy rivers, natural brook banks |
| 0.6.0 | Lowlands, plateaus and valleys are laid out before single mountains; springs, brooks and dry beds |
| 0.5.0 | Calm rivers keep their level for hundreds of blocks; high, level and flooded banks depending on the place |
| 0.4.0 | Hills and high mountains, climate, about 45 biomes, fix for worlds stuck at 97% |
| 0.3.0 | Rivers follow smooth curves, asymmetric bends, natural confluences |
| 0.2.0 | One world type with a settings screen and a live map, pregeneration |
| 0.1.0 | Own terrain engine: plates, mountains, plateaus, rivers, lakes, waterfalls, rare deltas |

Details and pictures (in Russian): [CHANGELOG.md](CHANGELOG.md).

## Building

Requires JDK 21.

```
gradlew build        # jar in build/libs
gradlew runClient    # start the game with the mod
```

## Credits

- Ideas, data and the code of the cliff vines from Orogeny (MIT, same author).
- Architecture inspired by the analysis of [StrataFront](https://github.com/lenentwin/StrataFront) by
  **lenentwin** (MPL-2.0). Tellus Orogeny does not contain StrataFront code. All rights to StrataFront
  belong to its author.

- The way valleys branch on mountain sides follows an idea from *Dendry: A Procedural Model for Dendritic
  Patterns* by M. Gaillard, B. Benes, E. Guérin, E. Galin, D. Rohmer and M.-P. Cani (I3D 2019). Own code.
- The idea of gullies as stripes that run down the slope is known from Clay John and from the
  [erosion filter](https://blog.runevision.com/2026/03/fast-and-gorgeous-erosion-filter.html) of Rune Skovbo
  Johansen (MPL-2.0). Own code.
- Some ideas from Monolith WorldGen (same author).
- Not related to the mod [Tellus](https://modrinth.com/mod/tellus) by Yucareux, which recreates the real Earth.

## License

Copyright (c) 2026 DLAutyba. [MPL-2.0](LICENSE) since 0.8.15.3: use and share the mod freely, also in modpacks; whoever changes its files and passes them on keeps
those files open under the same licence. Versions up to 0.8.15.2 were given out under MIT and stay so. Contains template files from the NeoForge MDK, MIT, see
[TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt). The Gradle wrapper is Apache-2.0.

Minecraft is a trademark of Mojang AB. This project is not affiliated with Mojang or Microsoft.

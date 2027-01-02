package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

// ---------------------------------------------------------- per column

/** Result of shaping one column by rivers and lakes. */
final class Water {
    double ground;
    /** Water surface Y, or NaN when the column is dry (the sea is handled by the caller). */
    double surface;
    double riverWidth;
    boolean lake;
    /** Raised by a river delta. */
    boolean delta;
    /** Width of the delta channel the column lies in, or 0. */
    double deltaChannel;
    /** A river channel out in the sea, past the coast: sea floor and sea biome. */
    boolean offshore, silted;
    /** Low ground beside a river that its water stands on. */
    boolean flood;
    /** The bed of a stream that has no water most of the year. */
    boolean dryBed;
    /** The stony strip along a mountain lake. */
    boolean shore;
    /** The bare flat along a lake without a way out, or the floor of one that dried up. */
    boolean salt;
    /** Soil by the water that never dries: the strip along a river or a lake, hardly above it. */
    boolean damp;
    /** Fast water above and below a waterfall, and the ground right by it (see {@link Falls#byFall}). */
    boolean rush;
    /** On the cliff by a waterfall: how far its layers of rock stand out, in blocks (see {@link Falls#byFall}). */
    double ledge;
    /** What the ground by a river or in a dry bed is, as a kind of {@link Surface}, or 0 (see {@link Channels#bankOf}). */
    byte bank;
    /** Used by {@link Hydrology#apply}: see {@link LakeShores#lakeShore} and {@link LakeShores#shoreLine}. */
    double smooth;
    /** In a river and right beside it: how strong its current is, 0..1, and which way it runs (a direction of length 1). */
    double power, load, flowX, flowZ;
    /** How far the water of the nearest river is, in blocks (less than 0 in it, 99 where there is none close by). */
    double beside;
    /** About how many blocks the shore of a lake is away, on land. */
    double lakeside;
    /** Beside a waterfall: from a buttress of rock, 0, to a cleft, 1. */
    double cleft;
    /** How much higher or lower the bank of a brook is here than along its way. */
    double tuft, tuft2;
    /** How far the ledge beside a brook goes in or out within a few steps. */
    double nook;
    final double[] line = new double[2];
    /** What the steps of {@link Hydrology#apply} hand on to each other. */
    double riverDist, rag, lakeOff, wetDist, shoreRim, hEff;
    boolean stony, crust, soaked;
    double channel, bed, dryTop, shape1, shape2, wallMin, wallLevel, otherMin, otherLevel;
    int shape1Of;
    /** What the rivers around add to the humidity here, and how much this is the floor of a broad valley, 0..1: see {@link LakeShores#moisten}. */
    double moist, floor;
    /** How well the roots of trees reach the water of a river here, 0..1: in dry country a strip of woods stands there. */
    double roots;
    /** In a river that runs into the sea: how many blocks past the shoreline the column lies, and how far from the middle, 0..1. */
    double seaward, across;
    /** How much of the ground is sand and gravel here, 0..1; only by the rivers of swamps. */
    double loose;
    /** The column looked at. */
    double atX, atZ;
    /** For the sides of canyons there: how the layers of rock lie, and buttresses and alcoves. NaN until somebody asks. */
    double layers, alcove;
    /** Whether the side of a canyon is near, and how high fallen rock lies at its foot (no height where there is none). */
    boolean inCanyon;
    double fallen;
    double evenOut, lie, spur, fray, broad, open, bedWater, sideWater, rise, calm, beyond;
    /** How far the bank beside is that of a small brook (see {@link Channels#slumped}), 0..1. */
    double small;
    /** See {@link #ledge}. */
    double poolFrom, poolTo;
    /** How full the top block of the river's water is here, 1..8: see {@link RiverPiece#slide}. */
    int slide, bedSlide;
    /** Running water on top of that at the foot of a step, 1..7 (0: none), see {@link Channels#apron}. */
    int apron, bedApron;
    /** The hollow behind a waterfall under this part of its bed: see {@link Channels#hollowFloor}. */
    int hollow, bedHollow;
    /** River pieces near the column: how many, and for each its distance from the channel's edge, half width, reach, how far outside of its broad valley the column lies (1e9: it has none) and its level. */
    int near;
    /** How close a tunnel under a gentle mountain is, 0..1. */
    double close;
    double[] nearRiver = new double[80];
    /** For each piece: where along it (0..1) its nearest point lies. */
    double[] nearAt = new double[32];
    /** For {@link RiverPiece#lay}, and for {@link Reaches#valleyAround}: how far the points of a middle line are, squared. */
    final double[] plain = new double[3], apart = new double[RiverPiece.AXIS + 1];
    int nearest;
    /** Noise at the column that all rivers near it share, or NaN: how steep the sides of valleys are, which terraces are left, how the steps of the plain stray. */
    double sideLie, sideKept, stray;
    /** The same for how the foot of their sides sways, by the size of the noise. */
    final double[] grain = new double[Reaches.GRAINS];
}

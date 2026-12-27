package dev.tellus.engine;

/** Debug: the river pieces around a point, with their ends and links. Usage: KnotProbe seed x z r */
public final class KnotProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int x = Integer.parseInt(a[1]), z = Integer.parseInt(a[2]), r = Integer.parseInt(a[3]);
        h.forEachRiver(x - r, z - r, x + r, z + r, p -> {
            if (p.maxX < x - r || p.minX > x + r || p.maxZ < z - r || p.minZ > z + r) return;
            long n = p.pb.node, d = h.drainage.next(n);
            System.out.printf("node %d,%d (%.0f,%.0f) -> %d,%d acc %.0f trib %b segs %d w %.1f..%.1f from %.0f,%.0f to %.0f,%.0f lake %b coastal %b sea %b coastTg %.3f tribToSea %.2f%n",
                    RiverNodes.ni(n), RiverNodes.nj(n), h.nodes.nodeX(n), h.nodes.nodeZ(n), RiverNodes.ni(d), RiverNodes.nj(d), h.levels.acc(n), p.trib, p.segs,
                    p.w[0], p.w[p.segs], p.x[0], p.z[0], p.x[p.segs], p.z[p.segs], h.drainage.wetLakeAt(n) != null, p.coastal, p.sea, p.coastTg, p.tribToSea);
            double[] cq = new double[2];
            h.courses.coursePoint(n, cq);
            System.out.printf("   course point %.0f,%.0f width %.1f%n", cq[0], cq[1], Streams.width(h.levels.acc(n)));
            for (FallProfile l : new FallProfile[]{p.pa, p.pb}) {
                if (l == null) continue;
                System.out.printf("   link from %d,%d: drop %.2f len %.0f slope %.4f falls %d steep %.2f -> omega(60) %.2f%n", RiverNodes.ni(l.node), RiverNodes.nj(l.node),
                        l.drop, l.len, l.drop / l.len, l.at.length, p.steep, Courses.meander(l, p.steep, p.w[p.segs / 2], 60, 7));
            }
        });
    }
}

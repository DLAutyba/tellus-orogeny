package dev.tellus.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlackstoneReplaceProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockAgeProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockRotProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.GravityProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.JigsawReplacementProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.LavaSubmergedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.NopProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.ProtectedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Takes from a building the blocks that fall into the chunk being made, before the game works through all of them. */
public final class TemplateCut {
    /** What changes each block by itself, never sideways: with these the building comes out the same. */
    private static final Set<Class<?>> BY_ITSELF = Set.of(BlackstoneReplaceProcessor.class, BlockAgeProcessor.class, BlockIgnoreProcessor.class, BlockRotProcessor.class,
            GravityProcessor.class, JigsawReplacementProcessor.class, LavaSubmergedBlockProcessor.class, NopProcessor.class, ProtectedBlockProcessor.class, RuleProcessor.class);
    /** Smaller ones are not worth it. */
    private static final int LARGE = 512;

    private TemplateCut() {}

    /** The blocks that end up within the box of the settings, in their order; all of them where that is not certain. */
    public static List<StructureTemplate.StructureBlockInfo> within(StructurePlaceSettings settings, BlockPos offset, List<StructureTemplate.StructureBlockInfo> blocks) {
        BoundingBox box = settings.getBoundingBox();
        if (box == null || blocks.size() < LARGE) return blocks;
        for (StructureProcessor p : settings.getProcessors()) if (!BY_ITSELF.contains(p.getClass())) return blocks;
        // (One source of chance for the whole building would run differently if blocks were left out.)
        if (settings.getRandom(BlockPos.ZERO) == settings.getRandom(BlockPos.ZERO)) return blocks;
        // Turned, mirrored and moved: worked out from three points, not for every block anew.
        BlockPos o = StructureTemplate.calculateRelativePosition(settings, BlockPos.ZERO), x = StructureTemplate.calculateRelativePosition(settings, new BlockPos(1, 0, 0)),
                z = StructureTemplate.calculateRelativePosition(settings, new BlockPos(0, 0, 1));
        int xx = x.getX() - o.getX(), xz = x.getZ() - o.getZ(), zx = z.getX() - o.getX(), zz = z.getZ() - o.getZ(), x0 = o.getX() + offset.getX(), z0 = o.getZ() + offset.getZ();
        List<StructureTemplate.StructureBlockInfo> in = new ArrayList<>();
        for (StructureTemplate.StructureBlockInfo b : blocks) {
            int bx = b.pos().getX(), bz = b.pos().getZ(), px = x0 + bx * xx + bz * zx, pz = z0 + bx * xz + bz * zz;
            if (px >= box.minX() && px <= box.maxX() && pz >= box.minZ() && pz <= box.maxZ()) in.add(b);
        }
        return in;
    }
}

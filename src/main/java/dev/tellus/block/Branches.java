package dev.tellus.block;

import dev.tellus.Tellus;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The thin wood of every kind of tree: see {@link BranchBlock}. */
public final class Branches {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Tellus.MOD_ID);
    private static final Map<Block, DeferredBlock<BranchBlock>> OF = new HashMap<>();

    static {
        add("oak", Blocks.OAK_LOG, Blocks.OAK_WOOD);
        add("birch", Blocks.BIRCH_LOG, Blocks.BIRCH_WOOD);
        add("spruce", Blocks.SPRUCE_LOG, Blocks.SPRUCE_WOOD);
        add("acacia", Blocks.ACACIA_LOG, Blocks.ACACIA_WOOD);
        add("dark_oak", Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_WOOD);
        add("jungle", Blocks.JUNGLE_LOG, Blocks.JUNGLE_WOOD);
        add("cherry", Blocks.CHERRY_LOG, Blocks.CHERRY_WOOD);
    }

    private Branches() {}

    private static void add(String wood, Block log, Block like) {
        // (Solid like a log, so that the game takes its top for ground and water does not wash it away.)
        OF.put(log, BLOCKS.registerBlock(wood + "_branch", p -> new BranchBlock(log, p), BlockBehaviour.Properties.ofFullCopy(like).noOcclusion().forceSolidOn()));
    }

    /** The branch that belongs to a log, {@code thin} steps of two sixteenths narrower than a block (1 to 6). */
    public static BlockState of(Block log, int thin) {
        DeferredBlock<BranchBlock> b = OF.get(log);
        return b == null ? log.defaultBlockState() : b.get().defaultBlockState().setValue(BranchBlock.SIZE, 7 - thin);
    }
}

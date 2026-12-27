package dev.tellus.block;

import com.mojang.serialization.MapCodec;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Wood thinner than a block, in six sizes: the stems of young trees, the arms of grown ones and the twigs at their ends.
 * It reaches out to every piece of wood beside it, down to the ground it stands on, and on into the leaves it carries.
 * Bark on all sides, so that no sawn end shows.
 */
public final class BranchBlock extends Block {
    /** From 1 to 6: 4, 6, 8, 10, 12 or 14 sixteenths of a block wide. */
    public static final IntegerProperty SIZE = IntegerProperty.create("size", 1, 6);
    private static final Map<Direction, BooleanProperty> SIDES = PipeBlock.PROPERTY_BY_DIRECTION;
    private static final Direction[] ALL = Direction.values();
    private static final VoxelShape[] SHAPES = shapes();

    private final Block log;

    /** {@code log} is the wood of the game it belongs to. */
    public BranchBlock(Block log, Properties properties) {
        super(properties);
        this.log = log;
        BlockState s = stateDefinition.any().setValue(SIZE, 3);
        for (var side : SIDES.values()) s = s.setValue(side, false);
        registerDefaultState(s);
    }

    private static VoxelShape[] shapes() {
        VoxelShape[] all = new VoxelShape[6 * 64];
        for (int size = 1; size <= 6; size++) {
            double a = 7 - size, b = 9 + size;
            for (int k = 0; k < 64; k++) {
                VoxelShape s = Block.box(a, a, a, b, b, b);
                for (Direction d : ALL) if ((k & 1 << d.ordinal()) != 0) {
                    s = Shapes.or(s, Block.box(d.getStepX() < 0 ? 0 : a, d.getStepY() < 0 ? 0 : a, d.getStepZ() < 0 ? 0 : a,
                            d.getStepX() > 0 ? 16 : b, d.getStepY() > 0 ? 16 : b, d.getStepZ() > 0 ? 16 : b));
                }
                all[(size - 1) * 64 + k] = s;
            }
        }
        return all;
    }

    @Override
    protected MapCodec<BranchBlock> codec() {
        return simpleCodec(p -> new BranchBlock(log, p));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(SIZE).add(SIDES.values().toArray(BooleanProperty[]::new));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        int k = (state.getValue(SIZE) - 1) * 64;
        for (Direction d : ALL) if (state.getValue(SIDES.get(d))) k |= 1 << d.ordinal();
        return SHAPES[k];
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction to, BlockState there, LevelAccessor level, BlockPos pos, BlockPos next) {
        return joined(state, level, pos);
    }

    /** The same branch, reaching out to what stands around it. */
    public static BlockState joined(BlockState state, LevelAccessor level, BlockPos pos) {
        int wood = 0, leaves = 0;
        for (Direction d : ALL) {
            BlockPos next = pos.relative(d);
            BlockState there = level.getBlockState(next);
            if (there.is(BlockTags.LOGS) || d == Direction.DOWN && !there.is(BlockTags.LEAVES) && there.isFaceSturdy(level, next, Direction.UP)) wood |= 1 << d.ordinal();
            else if (there.is(BlockTags.LEAVES)) leaves |= 1 << d.ordinal();
        }
        // (Straight on into the leaves: ending short of them, the stem left a gap under its crown.)
        for (Direction d : ALL) {
            boolean on = (wood & 1 << d.ordinal()) != 0 || (leaves & 1 << d.ordinal()) != 0 && (wood & 1 << d.getOpposite().ordinal()) != 0;
            state = state.setValue(SIDES.get(d), on);
        }
        return state;
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    /** There is no item of it: whoever picks it gets the log. */
    @Override
    public ItemStack getCloneItemStack(LevelReader level, BlockPos pos, BlockState state) {
        return new ItemStack(log);
    }

    @Override
    public int getFlammability(BlockState state, BlockGetter level, BlockPos pos, Direction face) {
        return 5;
    }

    @Override
    public int getFireSpreadSpeed(BlockState state, BlockGetter level, BlockPos pos, Direction face) {
        return 5;
    }
}

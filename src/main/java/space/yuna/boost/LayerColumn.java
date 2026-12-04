package space.yuna.boost;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.world.level.block.state.BlockState;

/* One count_on_every_layer getPositions call owns this state. */
public final class LayerColumn {
    public final int startY;
    public final IntArrayList ground = new IntArrayList(4);
    public int nextY;
    public BlockState above;
    public boolean exhausted;

    public LayerColumn(int startY, BlockState top) {
        this.startY = startY;
        this.nextY = startY;
        this.above = top;
    }
}

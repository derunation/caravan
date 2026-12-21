package com.example.caravan.item;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * The data stored on a Caravan Marker: the target village position and the
 * recorded villager trade (input costs + resulting item).
 */
public record TradeRecord(BlockPos villagePos, List<ItemStack> costs, ItemStack result)
{
    private static final String TAG_VILLAGE_POS = "village_pos";
    private static final String TAG_COSTS = "costs";
    private static final String TAG_RESULT = "result";

    public CompoundTag save()
    {
        final CompoundTag tag = new CompoundTag();
        tag.putLong(TAG_VILLAGE_POS, villagePos.asLong());
        final ListTag list = new ListTag();
        for (final ItemStack cost : costs)
        {
            list.add(cost.save(new CompoundTag()));
        }
        tag.put(TAG_COSTS, list);
        tag.put(TAG_RESULT, result.save(new CompoundTag()));
        return tag;
    }

    public static TradeRecord load(final CompoundTag tag)
    {
        final List<ItemStack> costs = new ArrayList<>();
        final ListTag list = tag.getList(TAG_COSTS, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            costs.add(ItemStack.of(list.getCompound(i)));
        }
        return new TradeRecord(
            BlockPos.of(tag.getLong(TAG_VILLAGE_POS)),
            costs,
            ItemStack.of(tag.getCompound(TAG_RESULT)));
    }

    public void writeToBuffer(final FriendlyByteBuf buffer)
    {
        buffer.writeBlockPos(villagePos);
        buffer.writeVarInt(costs.size());
        for (final ItemStack cost : costs)
        {
            buffer.writeItem(cost);
        }
        buffer.writeItem(result);
    }

    public static TradeRecord readFromBuffer(final FriendlyByteBuf buffer)
    {
        final BlockPos villagePos = buffer.readBlockPos();
        final int costCount = buffer.readVarInt();
        final List<ItemStack> costs = new ArrayList<>(costCount);
        for (int i = 0; i < costCount; i++)
        {
            costs.add(buffer.readItem());
        }
        final ItemStack result = buffer.readItem();
        return new TradeRecord(villagePos, costs, result);
    }
}

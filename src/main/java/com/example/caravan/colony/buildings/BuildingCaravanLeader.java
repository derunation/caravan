package com.example.caravan.colony.buildings;

import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.example.caravan.colony.buildings.modules.CaravanStockModule;
import com.example.caravan.CaravanMod;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.core.colony.buildings.AbstractBuilding;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Tuple;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The caravan hut building. Hosts the Caravan Leader's work module (registered in
 * {@code ModBuildings}) and provides the storage chest the leader dumps his trade
 * results into.
 */
public class BuildingCaravanLeader extends AbstractBuilding
{
    private static final String SCHEMATIC_NAME = "caravanleader";
    private static final int MAX_LEVEL = 5;

    public BuildingCaravanLeader(final IColony colony, final BlockPos pos)
    {
        super(colony, pos);
    }

    @Override
    public String getSchematicName()
    {
        return SCHEMATIC_NAME;
    }

    /**
     * 每个商队小屋从存档加载时检查一次蓝图路径；过程异步，不阻塞服务端主线程。
     */
    @Override
    public void deserializeNBT(final HolderLookup.Provider provider, final CompoundTag tag)
    {
        super.deserializeNBT(provider, tag);
        CaravanBlueprintFixer.schedule(this, provider);
    }

    @Override
    public int getMaxBuildingLevel()
    {
        return MAX_LEVEL;
    }

    /**
     * 恢复 MineColonies 原生清理流程；仅为规避 1.1.1448 原生
     * AbstractBuilding.onRequestedRequestCancelled 在 require 映射缺项时拆箱 NPE 而保留兜底 catch。
     * 不再把 Delivery 取消/完成当作商队成果已交付的信号。
     */
    @Override
    public void onRequestedRequestCancelled(final IRequestManager manager, final IRequest<?> request)
    {
        try
        {
            super.onRequestedRequestCancelled(manager, request);
        }
        catch (final Exception ignored)
        {
            // MineColonies 1.1.1448 的 AbstractBuilding.onRequestedRequestCancelled 会直接对
            // getCitizensByRequest().remove(request.getId()) 的返回值拆箱；缺少记录时会抛 NPE。
            // 保持异常不逃逸，避免中断原生取消/清理流程。
        }
    }

    /**
     * （IAltersRequiredItems.alterItemsToBeKept）之外，直接把【绿宝石最低存量】
     * 作为【强制保留】条目加入（并置于 Map 首位优先匹配）。
     * 否则在部分环境下（模块遍历未被取货机制调用、或存在多个绿宝石保留条目时
     * 遍历顺序不定）快递员清仓会把全部绿宝石取走。
     */
    @Override
    public Map<Predicate<ItemStack>, Tuple<Integer, Boolean>> getRequiredItemsAndAmount()
    {
        final Map<Predicate<ItemStack>, Tuple<Integer, Boolean>> result = new LinkedHashMap<>();
        final CaravanStockModule stock = getFirstModuleOccurance(CaravanStockModule.class);
        if (stock != null && stock.getMinEmeraldStock() > 0)
        {
            final int keep = stock.getMinEmeraldStock() * CaravanStockModule.EMERALD_PER_STACK;
            result.put(
                stack -> !stack.isEmpty() && stack.getItem() == Items.EMERALD,
                new Tuple<>(keep, true));
        }
        // 否则帐篷送达小屋后会被 pickup 立即取走，商队永远拿不到帐篷。
        result.put(
            stack -> !stack.isEmpty() && stack.getItem() == CaravanMod.CARAVAN_TENT.get(),
            new Tuple<>(1, true));
        result.putAll(super.getRequiredItemsAndAmount());
        return result;
    }
}

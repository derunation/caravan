package com.example.caravan.colony.buildings.modules;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 商队交易订单：请求系统中用于可视化和原生推进的一次“交易类型”节点。
 *
 * <p>例如：4× 商队交易（1 绿宝石 → 16 箭）。它挂在商队接管的主请求下，
 * 成本物品由真实的原生 Stack 子请求补足；只有商队 resolver 会处理它，
 * {@link #matches(ItemStack)} 恒为 false，避免仓库/工匠误把订单当成普通可交付请求。</p>
 */
public class CaravanTradeOrderRequestable implements IDeliverable
{
    private static final Set<TypeToken<?>> TYPE_TOKENS = ImmutableSet.of(
        TypeToken.of(CaravanTradeOrderRequestable.class),
        TypeToken.of(IDeliverable.class));

    private final List<ItemStack> costs;
    private final ItemStack result;
    private final int trades;

    public CaravanTradeOrderRequestable(final List<ItemStack> costs, final ItemStack result, final int trades)
    {
        final ImmutableList.Builder<ItemStack> builder = ImmutableList.builder();
        for (final ItemStack cost : costs)
        {
            if (!cost.isEmpty())
            {
                builder.add(cost.copy());
            }
        }
        this.costs = builder.build();
        this.result = result.copy();
        this.trades = Math.max(1, trades);
    }

    /** 每次交易的消耗物品（可能有两项），数量是单次交易的成本。 */
    public List<ItemStack> getCosts()
    {
        return costs;
    }

    /** 每次交易的产出物品，数量是单次交易的产出。 */
    public ItemStack getResultStack()
    {
        return result;
    }

    /** 该订单要执行的交易次数。 */
    public int getTrades()
    {
        return trades;
    }

    @Override
    public boolean matches(final ItemStack stack)
    {
        // 交易订单不是普通可交付请求，只有 CaravanTradeRequestResolver 可以处理。
        return false;
    }

    @Override
    public int getCount()
    {
        return trades;
    }

    @Override
    public int getMinimumCount()
    {
        return trades;
    }

    @Override
    public ItemStack getResult()
    {
        return result.copyWithCount(result.getCount() * trades);
    }

    @Override
    public void setResult(final ItemStack result)
    {
        // 不可变。
    }

    @Override
    public IDeliverable copyWithCount(final int count)
    {
        return new CaravanTradeOrderRequestable(costs, result, count);
    }

    @Override
    public Set<TypeToken<?>> getSuperClasses()
    {
        return TYPE_TOKENS;
    }

    @Override
    public boolean equals(final Object o)
    {
        if (this == o)
        {
            return true;
        }
        if (!(o instanceof CaravanTradeOrderRequestable that))
        {
            return false;
        }
        if (trades != that.trades || !ItemStack.matches(result, that.result) || costs.size() != that.costs.size())
        {
            return false;
        }
        for (int i = 0; i < costs.size(); i++)
        {
            if (!ItemStack.matches(costs.get(i), that.costs.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(trades, result.getItem(), result.getCount(), costs.size());
    }

    @Override
    public String toString()
    {
        return "CaravanTradeOrder{trades=" + trades + ", costs=" + costs + ", result=" + result + '}';
    }
}

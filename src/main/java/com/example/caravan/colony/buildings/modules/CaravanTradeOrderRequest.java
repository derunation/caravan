package com.example.caravan.colony.buildings.modules;

import com.minecolonies.api.colony.requestsystem.requestable.IStackBasedTask;
import com.minecolonies.api.colony.requestsystem.requester.IRequester;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.core.colony.requestsystem.requests.AbstractRequest;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 商队交易订单在请求树中的显示：
 * <ul>
 *   <li>左侧图标：原版 {@code empty_slot_emerald} 空槽纹理（作为“商队交易”类别图标）；</li>
 *   <li>文本：{@code 商队交易}；</li>
 *   <li>右侧任务图标：由客户端装饰器统一绘制，按顺序显示该笔交易的全部成本物品
 *       （如 {@code [绿宝石][书]}）、箭头和产出物品及单次数量角标。</li>
 * </ul>
 * 图标/角标由 MineColonies 的 RequestTreeWindowModule 基于 {@link IStackBasedTask} 自动绘制。
 */
public class CaravanTradeOrderRequest extends AbstractRequest<CaravanTradeOrderRequestable> implements IStackBasedTask
{
    private static final ResourceLocation EMPTY_SLOT_EMERALD =
        new ResourceLocation("minecraft", "textures/item/empty_slot_emerald.png");

    public CaravanTradeOrderRequest(
        final IRequester requester,
        final IToken<?> token,
        final RequestState state,
        final CaravanTradeOrderRequestable requestable)
    {
        super(requester, token, state, requestable);
    }

    @Override
    public MutableComponent getShortDisplayString()
    {
        final CaravanTradeOrderRequestable order = getRequest();
        return Component.translatable("com.caravan.request.trade.short",
            order.getTrades(), costsText(order.getCosts()), resultText(order.getResultStack()));
    }

    /**
     * 请求树左侧不使用物品图标：返回空列表让 MineColonies 回退到 {@link #getDisplayIcon()}
     * 的 Image 控件，从而显示原版 empty_slot_emerald 空槽纹理而不是具体成本物品。
     */
    @Override
    public List<ItemStack> getDisplayStacks()
    {
        return List.of();
    }

    @Override
    public ResourceLocation getDisplayIcon()
    {
        return EMPTY_SLOT_EMERALD;
    }

    /** 请求树右侧的 IStackBasedTask 图标使用交易产出。 */
    @Override
    public MutableComponent getDisplayPrefix()
    {
        return Component.translatable("com.caravan.request.trade.prefix", getRequest().getTrades());
    }

    @Override
    public int getDisplayCount()
    {
        return getRequest().getResultStack().getCount();
    }

    @Override
    public ItemStack getTaskStack()
    {
        return getRequest().getResultStack();
    }

    private static MutableComponent costsText(final List<ItemStack> costs)
    {
        final MutableComponent text = Component.literal("");
        for (int i = 0; i < costs.size(); i++)
        {
            if (i > 0)
            {
                text.append(" + ");
            }
            text.append(stackText(costs.get(i)));
        }
        return text;
    }

    private static MutableComponent resultText(final ItemStack stack)
    {
        return stackText(stack);
    }

    private static MutableComponent stackText(final ItemStack stack)
    {
        return Component.literal(stack.getCount() + " ").append(stack.getHoverName());
    }
}

package com.example.caravan.colony.buildings.modules;

import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.requestsystem.factory.IFactoryController;
import com.minecolonies.api.colony.requestsystem.request.IRequestFactory;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requester.IRequester;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.core.colony.requestsystem.requests.StandardRequestFactories;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 商队交易订单请求的 NBT/网络序列化（1.20.1 Forge）。
 * 独立序列化 ID，不能与旧版本（已废弃但仍用于旧存档清理）的 30012 冲突。
 */
public class CaravanTradeOrderRequestFactory implements IRequestFactory<CaravanTradeOrderRequestable, CaravanTradeOrderRequest>
{
    private static final short SERIALIZATION_ID = 30014;
    private static final String TAG_TRADES = "trades";
    private static final String TAG_COSTS = "costs";
    private static final String TAG_RESULT = "result";

    @Override
    public CaravanTradeOrderRequest getNewInstance(
        final CaravanTradeOrderRequestable requestable,
        final IRequester requester,
        final IToken<?> token,
        final RequestState state)
    {
        return new CaravanTradeOrderRequest(requester, token, state, requestable);
    }

    @Override
    public TypeToken<? extends CaravanTradeOrderRequest> getFactoryOutputType()
    {
        return TypeToken.of(CaravanTradeOrderRequest.class);
    }

    @Override
    public TypeToken<? extends CaravanTradeOrderRequestable> getFactoryInputType()
    {
        return TypeToken.of(CaravanTradeOrderRequestable.class);
    }

    @Override
    public short getSerializationId()
    {
        return SERIALIZATION_ID;
    }

    @Override
    public CompoundTag serialize(
        final IFactoryController controller,
        final CaravanTradeOrderRequest request)
    {
        return StandardRequestFactories.serializeToNBT(controller, request,
            (factory, requestable) ->
            {
                final CompoundTag tag = new CompoundTag();
                tag.putInt(TAG_TRADES, requestable.getTrades());
                tag.put(TAG_RESULT, requestable.getResultStack().save(new CompoundTag()));
                final ListTag costs = new ListTag();
                for (final ItemStack cost : requestable.getCosts())
                {
                    costs.add(cost.save(new CompoundTag()));
                }
                tag.put(TAG_COSTS, costs);
                return tag;
            });
    }

    @Override
    public CaravanTradeOrderRequest deserialize(
        final IFactoryController controller,
        final CompoundTag tag)
    {
        return StandardRequestFactories.deserializeFromNBT(controller, tag,
            (factory, nbt) ->
            {
                final List<ItemStack> costs = new ArrayList<>();
                for (final Tag costTag : nbt.getList(TAG_COSTS, Tag.TAG_COMPOUND))
                {
                    final ItemStack cost = ItemStack.of((CompoundTag) costTag);
                    if (!cost.isEmpty())
                    {
                        costs.add(cost);
                    }
                }
                final ItemStack result = ItemStack.of(nbt.getCompound(TAG_RESULT));
                return new CaravanTradeOrderRequestable(costs, result, nbt.getInt(TAG_TRADES));
            },
            (requestable, token, requester, state) ->
                new CaravanTradeOrderRequest(requester, token, state, requestable));
    }

    @Override
    public void serialize(
        final IFactoryController controller,
        final CaravanTradeOrderRequest request,
        final FriendlyByteBuf buffer)
    {
        StandardRequestFactories.serializeToFriendlyByteBuf(controller, request, buffer,
            (factory, buf, requestable) ->
            {
                buf.writeVarInt(requestable.getTrades());
                buf.writeItem(requestable.getResultStack());
                buf.writeVarInt(requestable.getCosts().size());
                for (final ItemStack cost : requestable.getCosts())
                {
                    buf.writeItem(cost);
                }
            });
    }

    @Override
    public CaravanTradeOrderRequest deserialize(
        final IFactoryController controller,
        final FriendlyByteBuf buffer)
    {
        return StandardRequestFactories.deserializeFromFriendlyByteBuf(controller, buffer,
            (factory, buf) ->
            {
                final int trades = buf.readVarInt();
                final ItemStack result = buf.readItem();
                final int size = buf.readVarInt();
                final List<ItemStack> costs = new ArrayList<>();
                for (int i = 0; i < size; i++)
                {
                    final ItemStack cost = buf.readItem();
                    if (!cost.isEmpty())
                    {
                        costs.add(cost);
                    }
                }
                return new CaravanTradeOrderRequestable(costs, result, trades);
            },
            (requestable, token, requester, state) ->
                new CaravanTradeOrderRequest(requester, token, state, requestable));
    }
}

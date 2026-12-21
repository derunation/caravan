package com.example.caravan.network;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

/**
 * 客户端 → 服务器：设置某交易条目的【交易数量】（1..该交易最大可用次数）。
 */
public class CaravanTradeQuantityMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private int offerIndex;
    private int quantity;

    public CaravanTradeQuantityMessage()
    {
        super();
    }

    public CaravanTradeQuantityMessage(final IBuildingView buildingView, final int offerIndex, final int quantity)
    {
        super(buildingView);
        this.offerIndex = offerIndex;
        this.quantity = quantity;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.offerIndex = buffer.readVarInt();
        this.quantity = buffer.readVarInt();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeVarInt(offerIndex);
        buffer.writeVarInt(quantity);
    }

    @Override
        protected void onExecute(
        final NetworkEvent.Context context,
        final boolean onClientSide,
        final IColony colony,
        final BuildingCaravanLeader building)
    {
        final ServerPlayer player = context.getSender();
        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module != null)
        {
            module.setQuantity(offerIndex, quantity);
        }
    }
}

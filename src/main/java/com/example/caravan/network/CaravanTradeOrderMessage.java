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
 * 客户端 → 服务器：【总览】窗口中上移/下移某笔激活交易在顺序列表中的位置。
 * 【按需】交易按此顺序分配给请求系统。
 */
public class CaravanTradeOrderMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private int offerIndex;
    private boolean up;

    public CaravanTradeOrderMessage()
    {
        super();
    }

    public CaravanTradeOrderMessage(final IBuildingView buildingView, final int offerIndex, final boolean up)
    {
        super(buildingView);
        this.offerIndex = offerIndex;
        this.up = up;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.offerIndex = buffer.readVarInt();
        this.up = buffer.readBoolean();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeVarInt(offerIndex);
        buffer.writeBoolean(up);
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
            module.moveOffer(offerIndex, up);
        }
    }
}

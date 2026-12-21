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
 * 客户端 → 服务器：循环切换某个交易条目的执行模式（禁用/单次/重复）。
 */
public class CaravanTradeModeMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private int offerIndex;

    public CaravanTradeModeMessage()
    {
        super();
    }

    public CaravanTradeModeMessage(final IBuildingView buildingView, final int offerIndex)
    {
        super(buildingView);
        this.offerIndex = offerIndex;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.offerIndex = buffer.readVarInt();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeVarInt(offerIndex);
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
            module.cycleMode(offerIndex);
        }
    }
}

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
 * 客户端 → 服务器：玩家打开商队小屋 GUI 时发送，把建筑标记为脏，
 * 促使服务器尽快重新同步建筑视图（含【日志】等模块数据）。
 */
public class CaravanRefreshBuildingMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    public CaravanRefreshBuildingMessage()
    {
        super();
    }

    public CaravanRefreshBuildingMessage(final IBuildingView buildingView)
    {
        super(buildingView);
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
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
            module.startWaystoneRefresh();
        }
        building.markDirty();
    }
}

package com.example.caravan.network;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 客户端 → 服务器：从小屋中删除指定村民及其全部交易记录。
 */
public class CaravanDeleteVillagerMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private UUID villagerId;

    public CaravanDeleteVillagerMessage()
    {
        super();
    }

    public CaravanDeleteVillagerMessage(final IBuildingView buildingView, final UUID villagerId)
    {
        super(buildingView);
        this.villagerId = villagerId;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.villagerId = buffer.readUUID();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeUUID(villagerId);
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
            module.removeVillager(villagerId);
        }
    }
}

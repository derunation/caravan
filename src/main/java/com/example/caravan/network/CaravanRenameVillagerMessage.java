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
 * 客户端 → 服务器：为小屋中记录的村民设置自定义名称（空白 = 清除名称）。
 */
public class CaravanRenameVillagerMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private UUID villagerId;
    private String name;

    public CaravanRenameVillagerMessage()
    {
        super();
    }

    public CaravanRenameVillagerMessage(final IBuildingView buildingView, final UUID villagerId, final String name)
    {
        super(buildingView);
        this.villagerId = villagerId;
        this.name = name;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.villagerId = buffer.readUUID();
        this.name = buffer.readUtf(32);
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeUUID(villagerId);
        buffer.writeUtf(name, 32);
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
            module.renameVillager(villagerId, name);
        }
    }
}

package com.example.caravan.network;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanGuardModule;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

/** 客户端 → 服务器：选中/取消商队小屋【护卫】页中的某座卫兵塔（塔级指派）。 */
public class CaravanGuardAssignMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private BlockPos towerPos;
    private boolean assign;

    public CaravanGuardAssignMessage()
    {
        super();
    }

    public CaravanGuardAssignMessage(final IBuildingView buildingView, final BlockPos towerPos, final boolean assign)
    {
        super(buildingView);
        this.towerPos = towerPos;
        this.assign = assign;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.towerPos = new BlockPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt());
        this.assign = buffer.readBoolean();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeVarInt(towerPos.getX());
        buffer.writeVarInt(towerPos.getY());
        buffer.writeVarInt(towerPos.getZ());
        buffer.writeBoolean(assign);
    }

    @Override
        protected void onExecute(
        final NetworkEvent.Context context,
        final boolean onClientSide,
        final IColony colony,
        final BuildingCaravanLeader building)
    {
        final ServerPlayer player = context.getSender();
        final CaravanGuardModule module = building.getFirstModuleOccurance(CaravanGuardModule.class);
        if (module != null)
        {
            module.setTowerAssigned(towerPos, assign);
        }
    }
}

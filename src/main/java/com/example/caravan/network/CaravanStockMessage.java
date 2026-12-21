package com.example.caravan.network;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanStockModule;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

/**
 * 客户端 → 服务器：设置商队小屋的最小绿宝石库存。
 */
public class CaravanStockMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    private int minEmeraldStock;
    private int tentCarryCount;
    private int foodCarryCount;
    private int torchCarryCount;

    public CaravanStockMessage()
    {
        super();
    }

    public CaravanStockMessage(
        final IBuildingView buildingView,
        final int minEmeraldStock,
        final int tentCarryCount,
        final int foodCarryCount,
        final int torchCarryCount)
    {
        super(buildingView);
        this.minEmeraldStock = minEmeraldStock;
        this.tentCarryCount = tentCarryCount;
        this.foodCarryCount = foodCarryCount;
        this.torchCarryCount = torchCarryCount;
    }

    @Override
    protected void fromBytesOverride(final FriendlyByteBuf buffer)
    {
        this.minEmeraldStock = buffer.readVarInt();
        this.tentCarryCount = buffer.readVarInt();
        this.foodCarryCount = buffer.readVarInt();
        this.torchCarryCount = buffer.readVarInt();
    }

    @Override
    protected void toBytesOverride(final FriendlyByteBuf buffer)
    {
        buffer.writeVarInt(minEmeraldStock);
        buffer.writeVarInt(tentCarryCount);
        buffer.writeVarInt(foodCarryCount);
        buffer.writeVarInt(torchCarryCount);
    }

    @Override
        protected void onExecute(
        final NetworkEvent.Context context,
        final boolean onClientSide,
        final IColony colony,
        final BuildingCaravanLeader building)
    {
        final ServerPlayer player = context.getSender();
        final CaravanStockModule module = building.getFirstModuleOccurance(CaravanStockModule.class);
        if (module != null)
        {
            module.setMinEmeraldStock(minEmeraldStock);
            module.setTentCarryCount(tentCarryCount);
            module.setFoodCarryCount(foodCarryCount);
            module.setTorchCarryCount(torchCarryCount);
        }
    }
}

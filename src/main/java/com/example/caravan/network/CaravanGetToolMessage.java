package com.example.caravan.network;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.item.CaravanMarkerItem;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Sent from the hut's Settings tab: gives the player a Caravan Marker bound to
 * this hut.
 */
public class CaravanGetToolMessage extends CaravanBuildingServerMessage<BuildingCaravanLeader>
{

    public CaravanGetToolMessage()
    {
        super();
    }

    public CaravanGetToolMessage(final IBuildingView buildingView)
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
        final ItemStack marker = new ItemStack(CaravanMod.CARAVAN_MARKER.get());
        CaravanMarkerItem.setBoundHut(marker, building.getPosition());
        if (player.getInventory().add(marker))
        {
            player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("item.caravan.caravan_marker.bound",
                    building.getPosition().getX(), building.getPosition().getY(), building.getPosition().getZ())
                    .withStyle(net.minecraft.ChatFormatting.GRAY), true);
        }
        else
        {
            player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("item.caravan.caravan_marker.inventory_full")
                    .withStyle(net.minecraft.ChatFormatting.GRAY), true);
        }
    }
}

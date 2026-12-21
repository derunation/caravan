package com.example.caravan.network;

import com.minecolonies.api.network.IMessage;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.function.Supplier;

/**
 * Forge 1.20.1 network channel for the mod's own messages. Messages are registered in a
 * fixed order; the decoder creates a no-arg instance and calls {@link IMessage#fromBytes}.
 */
public final class CaravanNetwork
{
    private static final String PROTOCOL_VERSION = "1";

    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation("caravan", "main"),
        () -> PROTOCOL_VERSION,
        PROTOCOL_VERSION::equals,
        PROTOCOL_VERSION::equals);

    private static int nextMessageId = 0;

    private CaravanNetwork()
    {
    }

    /** Trigger class initialization and register all message types. */
    public static void init()
    {
    }

    static
    {
        register(CaravanCloseGuiMessage.class, CaravanCloseGuiMessage::new);
        register(CaravanDeleteVillagerMessage.class, CaravanDeleteVillagerMessage::new);
        register(CaravanGetToolMessage.class, CaravanGetToolMessage::new);
        register(CaravanGuardAssignMessage.class, CaravanGuardAssignMessage::new);
        register(CaravanRefreshBuildingMessage.class, CaravanRefreshBuildingMessage::new);
        register(CaravanRenameVillagerMessage.class, CaravanRenameVillagerMessage::new);
        register(CaravanStockMessage.class, CaravanStockMessage::new);
        register(CaravanTradeModeMessage.class, CaravanTradeModeMessage::new);
        register(CaravanTradeOrderMessage.class, CaravanTradeOrderMessage::new);
        register(CaravanTradeQuantityMessage.class, CaravanTradeQuantityMessage::new);
    }

    private static <T extends IMessage> void register(final Class<T> clazz, final Supplier<T> creator)
    {
        final int id = nextMessageId++;
        CHANNEL.registerMessage(
            id,
            clazz,
            (message, buffer) -> message.toBytes(buffer),
            buffer ->
            {
                final T message = creator.get();
                message.fromBytes(buffer);
                return message;
            },
            (message, contextSupplier) ->
            {
                final NetworkEvent.Context context = contextSupplier.get();
                context.enqueueWork(() -> message.onExecute(context, false));
                context.setPacketHandled(true);
            });
    }

    public static void sendToServer(final IMessage message)
    {
        CHANNEL.sendToServer(message);
    }
}

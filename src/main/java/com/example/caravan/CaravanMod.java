package com.example.caravan;

import com.example.caravan.block.BlockHutCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.example.caravan.colony.buildings.modules.CaravanTradeRequestResolverFactory;
import com.example.caravan.colony.buildings.modules.CaravanTradeOrderRequest;
import com.example.caravan.colony.buildings.modules.CaravanTradeOrderRequestFactory;
import com.example.caravan.colony.buildings.modules.CaravanTradeOrderRequestable;
import com.example.caravan.colony.buildings.modules.CaravanTradeRequestFactory;
import com.example.caravan.colony.buildings.modules.CaravanTradeRequest;
import com.example.caravan.colony.buildings.modules.CaravanTradeRequestable;
import com.example.caravan.colony.buildings.modules.VillagerTradeEntry;
import com.example.caravan.config.CaravanConfig;
import com.example.caravan.init.ModBuildings;
import com.example.caravan.init.ModJobs;
import com.example.caravan.item.CaravanMarkerItem;
import com.example.caravan.item.ItemCaravanTent;
import com.example.caravan.network.CaravanNetwork;
import com.example.caravan.tileentity.TileEntityCaravanLeader;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.api.colony.jobs.registry.JobEntry;
import com.minecolonies.api.colony.requestsystem.StandardFactoryController;
import com.minecolonies.api.colony.requestsystem.manager.RequestMappingHandler;
import com.minecolonies.api.sounds.EventType;
import com.minecolonies.api.sounds.ModSoundEvents;
import com.minecolonies.api.util.Tuple;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minecolonies Caravans / 模拟殖民地商队附属。
 *
 * <p>为 MineColonies 增加商队小屋、商队领袖/成员/护卫职业、交易列表、
 * 模拟旅行、请求系统联动与地图联动等玩法。</p>
 */
@Mod(CaravanMod.MODID)
public final class CaravanMod
{
    public static final String MODID = "caravan";
    public static final Logger LOGGER = LoggerFactory.getLogger(CaravanMod.class);

    public static final DeferredRegister<net.minecraft.world.level.block.Block> BLOCKS =
        DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);
    public static final DeferredRegister<Item> ITEMS =
        DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
        DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, MODID);
    /** MineColonies' building registry, exposed through our own namespace for the addon entry. */
    public static final DeferredRegister<BuildingEntry> BUILDINGS =
        DeferredRegister.create(new ResourceLocation("minecolonies", "buildings"), MODID);
    /** MineColonies' job registry, exposed through our own namespace for the addon jobs. */
    public static final DeferredRegister<JobEntry> JOBS =
        DeferredRegister.create(new ResourceLocation("minecolonies", "jobs"), MODID);

    /** The caravan hut block, placed by the build tool from the caravanleader blueprints. */
    public static final RegistryObject<BlockHutCaravanLeader> BLOCK_HUT_CARAVAN_LEADER =
        BLOCKS.register("blockhutcaravanleader", BlockHutCaravanLeader::new);

    /**
     * The hut block's item. Required so {@code new ItemStack(block)} works; without
     * it the block maps to {@code minecraft:air} and creative tab contents fail
     * with "The stack count must be 1 for 0 minecraft:air".
     */
    public static final RegistryObject<Item> ITEM_HUT_CARAVAN_LEADER =
        ITEMS.register("blockhutcaravanleader",
            () -> new BlockItem(BLOCK_HUT_CARAVAN_LEADER.get(), new Item.Properties()));

    /** Item used to record a villager trade plus the village location. */
    public static final RegistryObject<CaravanMarkerItem> CARAVAN_MARKER =
        ITEMS.register("caravan_marker", () -> new CaravanMarkerItem(new Item.Properties()));

    /** 商队帐篷（出行/休息消耗耐久，合成：羊毛 + 木棍 + 床）。 */
    public static final RegistryObject<ItemCaravanTent> CARAVAN_TENT =
        ITEMS.register("caravan_tent", () -> new ItemCaravanTent(new Item.Properties()));

    /** 本 mod 专属“商队/Caravan”创造标签页（图标 = MC 原版绿宝石）。 */
    public static final RegistryObject<CreativeModeTab> CARAVAN_CREATIVE_TAB =
        CREATIVE_TABS.register("caravan", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.caravan"))
            .icon(() -> new ItemStack(Items.EMERALD))
            .displayItems((params, output) ->
            {
                output.accept(ITEM_HUT_CARAVAN_LEADER.get());
                output.accept(CARAVAN_MARKER.get());
                output.accept(CARAVAN_TENT.get());
            })
            .build());

    /** Tile entity used by the caravan hut (MineColonies' own colony building tile entity). */
    public static final RegistryObject<BlockEntityType<TileEntityCaravanLeader>> TILE_CARAVAN_LEADER =
        BLOCK_ENTITIES.register("blockhutcaravanleader",
            () -> BlockEntityType.Builder.of(TileEntityCaravanLeader::new, BLOCK_HUT_CARAVAN_LEADER.get()).build(null));

    /** The Caravan Leader job entry（mod construction 中填充）。 */
    public static JobEntry JOB_CARAVAN_LEADER;

    /** 商队成员职业条目（mod construction 中填充）。 */
    public static JobEntry JOB_CARAVAN_MEMBER;

    public CaravanMod()
    {
        final IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        // 设置项（config/caravan-server.toml，可在游戏内用 Configured 编辑）。
        CaravanConfig.register();
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        CREATIVE_TABS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        BUILDINGS.register(modBus);
        JOBS.register(modBus);
        // 先创建职业条目（建筑模块的构造器需要它们），再创建建筑条目。
        ModJobs.registerJobs();
        ModBuildings.registerBuildings();
        modBus.addListener(CaravanMod::onCommonSetup);
        MinecraftForge.EVENT_BUS.addListener(CaravanMod::onVillagerJoinLevel);
        CaravanNetwork.init();
    }

    /** 未加载的交易目标村民在实体重新进入世界时补发模拟经验。 */
    private static void onVillagerJoinLevel(final EntityJoinLevelEvent event)
    {
        if (event.getLevel().isClientSide())
        {
            return;
        }
        if (!(event.getEntity() instanceof Villager villager))
        {
            return;
        }
        try
        {
            final ServerLevel level = (ServerLevel) event.getLevel();
            final UUID villagerId = villager.getUUID();
            for (final IColony colony : IColonyManager.getInstance().getAllColonies())
            {
                if (colony.getWorld() != level)
                {
                    continue;
                }
                for (final IBuilding building : colony.getServerBuildingManager().getBuildings().values())
                {
                    if (!building.hasModule(CaravanTradeModule.class))
                    {
                        continue;
                    }
                    final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
                    final VillagerTradeEntry entry = module.findVillager(villagerId);
                    if (entry != null && entry.pendingXp() > 0)
                    {
                        module.addVillagerTrades(villager, level);
                    }
                }
            }
        }
        catch (final Exception ex)
        {
            LOGGER.warn("Failed to grant pending villager xp", ex);
        }
    }

    /** CommonSetup 阶段注册自定义请求工厂并为本职业补音效表。 */
    private static void onCommonSetup(final FMLCommonSetupEvent event)
    {
        event.enqueueWork(() ->
        {
            try
            {
                StandardFactoryController.getInstance()
                    .registerNewFactory(new CaravanTradeRequestResolverFactory());
                StandardFactoryController.getInstance()
                    .registerNewFactory(new CaravanTradeRequestFactory());
                StandardFactoryController.getInstance()
                    .registerNewFactory(new CaravanTradeOrderRequestFactory());
                RequestMappingHandler.registerRequestableTypeMapping(
                    CaravanTradeRequestable.class, CaravanTradeRequest.class);
                RequestMappingHandler.registerRequestableTypeMapping(
                    CaravanTradeOrderRequestable.class, CaravanTradeOrderRequest.class);
            }
            catch (final Exception ex)
            {
                LOGGER.warn("Failed to register caravan trade request resolver factory", ex);
            }
            try
            {
                final Map<String, Map<EventType, List<Tuple<SoundEvent, SoundEvent>>>> soundMap =
                    ModSoundEvents.CITIZEN_SOUND_EVENTS;
                final Map<EventType, List<Tuple<SoundEvent, SoundEvent>>> deliverymanSounds =
                    soundMap.get("deliveryman");
                soundMap.putIfAbsent("caravan_leader", deliverymanSounds);
                soundMap.putIfAbsent("caravan_member", deliverymanSounds);
            }
            catch (final Exception ex)
            {
                LOGGER.warn("Failed to patch Minecolonies citizen sound map", ex);
            }
        });
    }
}

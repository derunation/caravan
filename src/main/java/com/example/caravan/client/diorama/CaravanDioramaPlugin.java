package com.example.caravan.client.diorama;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.moduleviews.CaravanLogModuleView;
import com.example.caravan.colony.jobs.JobCaravanLeader;
import com.minecolonies.api.colony.ICitizenDataView;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.IColonyView;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import dev.diorama.api.DioramaAddon;
import dev.diorama.api.DioramaApi;
import dev.diorama.api.DimensionId;
import dev.diorama.api.DioramaEntrypoint;
import dev.diorama.api.LayerContent;
import dev.diorama.api.MapLayer;
import dev.diorama.api.Marker;
import dev.diorama.api.ResourceId;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Diorama 地图联动（客户端）。
 *
 * <p>与 {@code CaravanJourneyMapPlugin} 同源：商队离开小屋或正在交易时，在 Diorama
 * 地图上用一个带状态文字的标记显示其位置；数据来自商队小屋【日志】模块的客户端视图。</p>
 *
 * <p>Diorama 通过 {@code @DioramaEntrypoint} 注解扫描各 mod，发现后实例化并回调
 * {@link #onReady(DioramaApi)}。未安装 Diorama 时本类不会被加载。</p>
 */
@DioramaEntrypoint
public final class CaravanDioramaPlugin implements DioramaAddon
{
    /** 图层名（Diorama 按名复用图层）。 */
    private static final String LAYER_NAME = "caravan";

    /** 刷新间隔（tick），与 JourneyMap 插件保持一致。 */
    private static final int UPDATE_INTERVAL = 5;

    /** 标记大小（Diorama 的 DOT_SIZE）。 */
    private static final int MARKER_SIZE = 6;

    /** Diorama 标签长度上限。 */
    private static final int MAX_LABEL_LENGTH = 32;

    private static final int COLOR_TRAVEL = 0x4CAF50;
    private static final int COLOR_NIGHT = 0x3F51B5;
    private static final int COLOR_CAMP = 0xFF9800;
    private static final int COLOR_ROUGH = 0x9C27B0;
    private static final int COLOR_TRADING = 0xFFC107;

    private static DioramaApi api;
    private static MapLayer layer;
    private static int lastSignature = Integer.MIN_VALUE;

    /**
     * Diorama 通过反射实例化入口点，必须是 public 无参构造器。
     */
    public CaravanDioramaPlugin()
    {
    }

    @Override
    public void onReady(final DioramaApi dioramaApi)
    {
        api = dioramaApi;
        MinecraftForge.EVENT_BUS.register(CaravanDioramaPlugin.class);
        CaravanMod.LOGGER.info("Diorama caravan overlay registered");
    }

    @SubscribeEvent
    public static void onClientTick(final TickEvent.ClientTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }
        if (api == null)
        {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null)
        {
            closeLayer();
            return;
        }
        if (mc.level.getGameTime() % UPDATE_INTERVAL != 0)
        {
            return;
        }
        update(mc);
    }

    private static void update(final Minecraft mc)
    {
        try
        {
            final CaravanLogModuleView log = findCaravanLogModule(mc);
            if (log == null || !log.hasLeader())
            {
                clearLayer();
                return;
            }

            final boolean away = log.isAway();
            final boolean trading = log.getStatus() == JobCaravanLeader.CaravanStatus.TRADING;
            if (!away && !trading)
            {
                clearLayer();
                return;
            }

            BlockPos pos;
            if (away && log.isWalkingThroughColony())
            {
                pos = leaderEntityPos(mc);
            }
            else if (away)
            {
                pos = interpolate(log);
            }
            else
            {
                pos = leaderEntityPos(mc);
            }
            if (pos == null && !away)
            {
                pos = log.getLeaderPos();
            }
            // 回到小屋附近（非出行状态）时不显示。
            if (!away && pos != null && pos.distSqr(log.getBuildingView().getID()) <= 36)
            {
                clearLayer();
                return;
            }
            if (pos == null)
            {
                return; // 尚无有效位置。
            }

            final String label = truncate(mapLabel(log));
            final int color = mapColor(log);
            final ResourceId icon = iconFor(log);
            final int signature = label.hashCode() * 31 + pos.hashCode() * 31 + color + icon.hashCode();
            if (signature == lastSignature && layer != null && layer.isOpen())
            {
                return; // 无变化，避免每 tick 重建图层内容。
            }
            lastSignature = signature;

            final ResourceLocation dimension = mc.level.dimension().location();
            final Marker marker = Marker.builder(
                    DimensionId.of(dimension.getNamespace(), dimension.getPath()),
                    pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
                .rgb(color)
                .icon(icon)
                .label(label)
                .size(MARKER_SIZE)
                .build();

            final MapLayer target = ensureLayer();
            if (target != null && target.isOpen())
            {
                target.replace(LayerContent.builder().add(marker).build());
            }
        }
        catch (final Throwable ex)
        {
            // 地图联动不能影响游戏。
            CaravanMod.LOGGER.warn("Failed to update Diorama caravan overlay", ex);
            closeLayer();
        }
    }

    private static MapLayer ensureLayer()
    {
        if (layer != null && layer.isOpen())
        {
            return layer;
        }
        if (api == null || api.world().isEmpty())
        {
            return null;
        }
        layer = api.openLayer(LAYER_NAME);
        return layer;
    }

    /** 清空图层内容（保留图层句柄，避免频繁开关）。 */
    private static void clearLayer()
    {
        lastSignature = Integer.MIN_VALUE;

        if (layer != null && layer.isOpen())
        {
            try
            {
                layer.replace(LayerContent.EMPTY);
            }
            catch (final Throwable ignored)
            {
                closeLayer();
            }
        }
    }

    private static void closeLayer()
    {
        lastSignature = Integer.MIN_VALUE;

        if (layer != null)
        {
            try
            {
                layer.close();
            }
            catch (final Throwable ignored)
            {
                // 已关闭或 API 失效。
            }
            layer = null;
        }
    }

    /**
     * Diorama 的图标（仅支持其内置 {@code textures/waypoint_icons/} 图标）。
     *
     * <p>按商队状态映射：旅行→storage、交易→villagers、扎营→home、露宿→bed、夜行→danger。</p>
     */
    private static ResourceId iconFor(final CaravanLogModuleView log)
    {
        return switch (log.getCampStatus())
        {
            case TRAVEL -> ResourceId.of("diorama", "storage");
            case TRADING -> ResourceId.of("diorama", "villagers");
            case CAMP -> ResourceId.of("diorama", "home");
            case ROUGH -> ResourceId.of("diorama", "bed");
            case NIGHT_TRAVEL -> ResourceId.of("diorama", "danger");
        };
    }

    private static String truncate(final String text)
    {
        if (text == null)
        {
            return "";
        }
        return text.length() <= MAX_LABEL_LENGTH ? text : text.substring(0, MAX_LABEL_LENGTH);
    }

    private static int mapColor(final CaravanLogModuleView log)
    {
        return switch (log.getCampStatus())
        {
            case CAMP -> COLOR_CAMP;
            case ROUGH -> COLOR_ROUGH;
            case NIGHT_TRAVEL -> COLOR_NIGHT;
            case TRADING -> COLOR_TRADING;
            case TRAVEL -> COLOR_TRAVEL;
        };
    }

    private static String mapLabel(final CaravanLogModuleView log)
    {
        return switch (log.getCampStatus())
        {
            case CAMP -> Component.translatable("com.caravan.journeymap.camping").getString();
            case ROUGH -> Component.translatable("com.caravan.journeymap.bivouac").getString();
            case NIGHT_TRAVEL -> Component.translatable("com.caravan.journeymap.night_travel").getString();
            case TRADING -> Component.translatable("com.caravan.journeymap.trading").getString();
            case TRAVEL -> Component.translatable("com.caravan.journeymap.outbound").getString();
        };
    }

    /** 从所有殖民地视图中查找商队小屋的【日志】模块视图。 */
    private static CaravanLogModuleView findCaravanLogModule(final Minecraft mc)
    {
        try
        {
            for (final IColonyView colony : IColonyManager.getInstance().getColonyViews(mc.level))
            {
                for (final IBuildingView building : colony.getClientBuildingManager().getBuildings().values())
                {
                    final List<CaravanLogModuleView> logs =
                        building.getModuleViews(CaravanLogModuleView.class);
                    if (!logs.isEmpty())
                    {
                        return logs.get(0);
                    }
                }
            }
        }
        catch (final Throwable ignored)
        {
            // 殖民地视图尚未同步完成时静默跳过。
        }
        return null;
    }

    private static BlockPos leaderEntityPos(final Minecraft mc)
    {
        if (mc.level == null)
        {
            return null;
        }
        try
        {
            for (final Entity entity : mc.level.entitiesForRendering())
            {
                if (entity instanceof AbstractEntityCitizen citizen)
                {
                    final ICitizenDataView data = citizen.getCitizenDataView();
                    if (data != null && data.getJobView() != null
                        && data.getJobView().getEntry().getKey()
                            .equals(CaravanMod.JOB_CARAVAN_LEADER.getKey()))
                    {
                        return citizen.blockPosition();
                    }
                }
            }
        }
        catch (final Throwable ignored)
        {
            // 殖民地数据尚未同步时静默跳过。
        }
        return null;
    }

    private static BlockPos interpolate(final CaravanLogModuleView log)
    {
        final BlockPos start = log.getAwayLegStart();
        final BlockPos end = log.getAwayLegEnd();
        if (start == null)
        {
            return end;
        }
        if (end == null || log.getAwayPhase() == JobCaravanLeader.AwayPhase.TRADING)
        {
            return start;
        }
        final int max = Math.max(1, log.getAwayMaxDistance());
        final int current = Math.max(0, Math.min(log.getAwayDistance(), max));
        final double progress = (double) (max - current) / max;
        return new BlockPos(
            (int) Math.round(start.getX() + (end.getX() - start.getX()) * progress),
            (int) Math.round(start.getY() + (end.getY() - start.getY()) * progress),
            (int) Math.round(start.getZ() + (end.getZ() - start.getZ()) * progress));
    }
}

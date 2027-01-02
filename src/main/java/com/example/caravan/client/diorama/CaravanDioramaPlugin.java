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
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;

/**
 * Diorama 地图联动（客户端）。
 *
 * <p>与 {@code CaravanJourneyMapPlugin} 同源：商队离开小屋或正在交易时，在 Diorama
 * 地图上用一个带状态文字的标记显示其位置；数据来自商队小屋【日志】模块的客户端视图。</p>
 *
 * <p>多商队殖民地：遍历所有殖民地内所有商队小屋的日志视图，为每个有领袖的商队各绘制
 * 一个标记（同一图层内多个 marker），而不是只取第一个找到的小屋。</p>
 *
 * <p>Diorama 通过 {@code @DioramaEntrypoint} 注解扫描各 mod，发现后实例化并回调
 * {@link #onReady(DioramaApi)}。未安装 Diorama 时本类不会被加载。</p>
 *
 * <p>Diorama 0.17.0 起，{@code AddonLayers.sync()} 会在首次绘制地图/切换世界时清空
 * 所有 addon 图层的内容，因此这里每次刷新都重新写入内容，不能依赖“签名未变”跳过。</p>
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

    /**
     * Diorama 通过反射实例化入口点，必须是 public 无参构造器。
     */
    public CaravanDioramaPlugin()
    {
    }

    @Override
    public void onReady(final DioramaApi dioramaApi)
    {
        closeLayer();
        api = dioramaApi;
        NeoForge.EVENT_BUS.register(CaravanDioramaPlugin.class);
        CaravanMod.LOGGER.info("Diorama caravan overlay registered");
    }

    @SubscribeEvent
    public static void onClientTick(final ClientTickEvent.Post event)
    {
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
            final List<CaravanLogModuleView> logs = findCaravanLogModules(mc);
            probeDiorama(logs, "lookup");
            if (logs.isEmpty())
            {
                clearLayer();
                return;
            }

            final ResourceLocation dimension = mc.level.dimension().location();
            final DimensionId dimensionId = DimensionId.of(dimension.getNamespace(), dimension.getPath());
            final LayerContent.Builder content = LayerContent.builder();
            int markerCount = 0;

            for (final CaravanLogModuleView log : logs)
            {
                if (!log.hasLeader())
                {
                    continue;
                }
                final boolean away = log.isAway();
                final boolean trading = log.getStatus() == JobCaravanLeader.CaravanStatus.TRADING;
                if (!away && !trading)
                {
                    continue;
                }

                BlockPos pos;
                if (away && log.isWalkingThroughColony())
                {
                    // 穿越殖民地：优先按领袖市民 ID 定位该商队自己的实体。
                    pos = leaderEntityPos(mc, log.getLeaderCitizenId());
                    if (pos == null)
                    {
                        pos = log.getLeaderPos();
                    }
                }
                else if (away)
                {
                    pos = interpolate(log);
                }
                else
                {
                    pos = leaderEntityPos(mc, log.getLeaderCitizenId());
                    if (pos == null)
                    {
                        pos = log.getLeaderPos();
                    }
                }
                // 回到小屋附近（非出行状态）时不显示该商队。
                if (!away && pos != null && pos.distSqr(log.getBuildingView().getID()) <= 36)
                {
                    continue;
                }
                if (pos == null)
                {
                    continue; // 该商队尚无有效位置。
                }

                final String label = truncate(mapLabel(log));
                final int color = mapColor(log);
                final ResourceId icon = iconFor(log);
                content.add(Marker.builder(
                        dimensionId,
                        pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
                    .rgb(color)
                    .icon(icon)
                    .label(label)
                    .size(MARKER_SIZE)
                    .build());
                markerCount++;
            }

            if (markerCount == 0)
            {
                clearLayer();
                return;
            }

            final MapLayer target = ensureLayer();
            if (target != null && target.isOpen())
            {
                target.replace(content.build());
                probeDiorama(logs, "replace");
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
        CaravanMod.LOGGER.info(
            "CaravanProbe: diorama openLayer name={} open={}",
            LAYER_NAME, layer != null && layer.isOpen());
        return layer;
    }

    /** 清空图层内容（保留图层句柄，避免频繁开关）。 */
    private static void clearLayer()
    {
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
     * 1.0.9-probe：每 100 刻记录一次全部商队日志视图与图层状态。
     */
    private static void probeDiorama(final List<CaravanLogModuleView> logs, final String phase)
    {
        try
        {
            final Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.level.getGameTime() % 100L != 0L)
            {
                return;
            }
            final StringBuilder views = new StringBuilder();
            for (final CaravanLogModuleView log : logs)
            {
                if (views.length() > 0)
                {
                    views.append(';');
                }
                views.append(log.getBuildingView().getID().toShortString())
                    .append("|leader=").append(log.hasLeader())
                    .append("|away=").append(log.isAway())
                    .append("|status=").append(log.getStatus())
                    .append("|pos=").append(log.getLeaderPos() != null ? log.getLeaderPos().toShortString() : "-");
            }
            CaravanMod.LOGGER.info(
                "CaravanProbe: diorama phase={} logs={} views=[{}] layerOpen={} world={}",
                phase, logs.size(), views, layer != null && layer.isOpen(), api != null && api.world().isPresent());
        }
        catch (final Throwable ignored)
        {
            // 探针不能影响地图联动。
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

    /** 从所有殖民地视图中收集所有商队小屋的【日志】模块视图（每个小屋最多一个）。 */
    private static List<CaravanLogModuleView> findCaravanLogModules(final Minecraft mc)
    {
        final List<CaravanLogModuleView> result = new ArrayList<>();
        try
        {
            for (final IColonyView colony : IColonyManager.getInstance().getColonyViews(mc.level))
            {
                for (final IBuildingView building : colony.getClientBuildingManager().getBuildings().values())
                {
                    result.addAll(building.getModuleViews(CaravanLogModuleView.class));
                }
            }
        }
        catch (final Throwable ignored)
        {
            // 殖民地视图尚未同步完成时静默跳过。
        }
        return result;
    }

    /**
     * 按领袖市民 ID 查找该商队自己的实体位置；旧数据无 ID 时回退到原逻辑（取任意商队领袖实体）。
     */
    private static BlockPos leaderEntityPos(final Minecraft mc, final int leaderCitizenId)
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
                    if (data == null)
                    {
                        continue;
                    }
                    if (leaderCitizenId > 0)
                    {
                        if (data.getId() == leaderCitizenId)
                        {
                            return citizen.blockPosition();
                        }
                    }
                    else if (data.getJobView() != null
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

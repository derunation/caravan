package com.example.caravan.colony.buildings;

import com.example.caravan.CaravanMod;
import com.ldtteam.structurize.blueprints.v1.Blueprint;
import com.ldtteam.structurize.storage.StructurePacks;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Tuple;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 商队小屋（及其子建筑）蓝图路径自检。
 *
 * <p><b>主建筑</b>：每个商队小屋从存档加载时（{@code BuildingCaravanLeader.deserializeNBT}）
 * 检查一次，只处理本模组的结构包 {@code Caravan}；路径无效时在
 * {@code trade/original}/{@code trade/byzantine} 中按尺寸 + 主方块偏移匹配。</p>
 *
 * <p><b>子建筑</b>：仅当主建筑使用 byzantine 风格（最终路径在 {@code trade/byzantine/}）时，
 * 检查它的住宅（residence → {@code dormN.blueprint}）与卫兵塔
 * （guardtower → {@code caravanguardN.blueprint}）子建筑（N 为子建筑等级，自 0 起）；
 * 若路径不在 {@code trade/byzantine/} 或结构包不是 {@code Caravan}，则改为对应蓝图。</p>
 *
 * <p><b>卡顿</b>：所有 {@code StructurePacks} 调用都在后台线程执行，
 * 主线程只做数据快照和最终应用。</p>
 */
public final class CaravanBlueprintFixer
{
    private static final String PACK = "Caravan";

    private static final String[] CANDIDATE_DIRS = {
        "trade/original",
        "trade/byzantine",
    };

    private CaravanBlueprintFixer()
    {
    }

    /**
     * 商队小屋加载后调用：异步检查主建筑路径，并在 byzantine 风格下检查子建筑。
     */
    public static void schedule(final BuildingCaravanLeader building, final HolderLookup.Provider provider)
    {
        try
        {
            if (building == null || provider == null)
            {
                return;
            }
            if (!PACK.equals(building.getStructurePack()))
            {
                return;
            }
            final String oldPath = building.getBlueprintPath();
            if (oldPath == null || oldPath.isBlank())
            {
                return;
            }
            final Tuple<BlockPos, BlockPos> corners = building.getCorners();
            if (corners == null || corners.getA() == null || corners.getB() == null)
            {
                return;
            }
            final IColony colony = building.getColony();
            if (colony == null)
            {
                return;
            }
            final MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            if (server == null)
            {
                return;
            }

            final BlockPos low = corners.getA();
            final BlockPos high = corners.getB();
            final Snapshot snapshot = new Snapshot(
                building, colony, oldPath, building.getPosition(), low,
                high.getX() - low.getX() + 1,
                high.getY() - low.getY() + 1,
                high.getZ() - low.getZ() + 1,
                provider, server);

            CompletableFuture.runAsync(() ->
            {
                try
                {
                    if (StructurePacks.getBlueprint(PACK, oldPath, provider) != null)
                    {
                        snapshot.valid = true;
                        return;
                    }
                    snapshot.newPath = findMatch(snapshot);
                }
                catch (final Throwable ex)
                {
                    CaravanMod.LOGGER.warn("[caravan] Failed to check blueprint '{}' for hut at {}",
                        oldPath, snapshot.position, ex);
                }
            }).whenComplete((ignored, ex) ->
            {
                if (ex != null)
                {
                    CaravanMod.LOGGER.warn("[caravan] Blueprint check failed for hut at {}", snapshot.position, ex);
                    return;
                }
                server.execute(() -> apply(snapshot));
            });
        }
        catch (final Throwable ex)
        {
            CaravanMod.LOGGER.warn("[caravan] Failed to schedule blueprint check", ex);
        }
    }

    /** 后台线程：按尺寸 + 主方块偏移匹配主建筑蓝图。 */
    private static String findMatch(final Snapshot snapshot)
    {
        if (snapshot.sizeX <= 0 || snapshot.sizeY <= 0 || snapshot.sizeZ <= 0)
        {
            return null;
        }
        for (final String dir : CANDIDATE_DIRS)
        {
            try
            {
                final java.util.List<Blueprint> candidates =
                    StructurePacks.getBlueprints(PACK, dir, snapshot.provider);
                for (final Blueprint bp : candidates)
                {
                    final String match = matches(bp, snapshot.position, snapshot.low,
                        snapshot.sizeX, snapshot.sizeY, snapshot.sizeZ);
                    if (match != null)
                    {
                        return dir + "/" + match;
                    }
                }
            }
            catch (final Throwable ignored)
            {
                // 目录不存在或加载失败时继续下一个候选。
            }
        }
        return null;
    }

    /** 若蓝图与本建筑尺寸/锚点一致，返回带扩展名的文件名；否则返回 null。 */
    private static String matches(final Blueprint bp, final BlockPos position, final BlockPos low,
        final int sizeX, final int sizeY, final int sizeZ)
    {
        if (bp.getSizeX() != sizeX || bp.getSizeY() != sizeY || bp.getSizeZ() != sizeZ)
        {
            return null;
        }
        final BlockPos offset = bp.getPrimaryBlockOffset();
        final BlockPos expectedLow = position.offset(-offset.getX(), -offset.getY(), -offset.getZ());
        if (!expectedLow.equals(low))
        {
            return null;
        }
        String name = bp.getFileName();
        if (name == null || name.isBlank())
        {
            return null;
        }
        if (!name.endsWith(".blueprint"))
        {
            name = name + ".blueprint";
        }
        return name;
    }

    /** 主线程：应用主建筑修复，并在 byzantine 风格下检查子建筑。 */
    private static void apply(final Snapshot snapshot)
    {
        try
        {
            if (!snapshot.valid && snapshot.newPath != null)
            {
                snapshot.building.setBlueprintPath(snapshot.newPath);
                rebuildBlueprintFuture(snapshot.building);
                snapshot.building.markDirty();
                notifyPlayers(snapshot.colony,
                    Component.translatable("com.caravan.blueprint.fixed", snapshot.newPath));
                CaravanMod.LOGGER.info("[caravan] Fixed blueprint path: {} -> {}",
                    snapshot.oldPath, snapshot.newPath);
            }
            final String finalPath = snapshot.newPath != null ? snapshot.newPath : snapshot.oldPath;
            if (finalPath != null && finalPath.replace('\\', '/').contains("byzantine"))
            {
                scheduleChildren(snapshot);
            }
        }
        catch (final Throwable ex)
        {
            CaravanMod.LOGGER.warn("[caravan] Failed to apply blueprint fix for {}", snapshot.oldPath, ex);
        }
    }

    /**
     * 主线程：收集 byzantine 商队小屋的子建筑（住宅、卫兵塔），后台检查目标蓝图，
     * 主线程应用修复。
     */
    private static void scheduleChildren(final Snapshot main)
    {
        try
        {
            final List<Child> children = new ArrayList<>();
            for (final BlockPos pos : main.building.getChildren())
            {
                final IBuilding child = main.colony.getServerBuildingManager().getBuilding(pos);
                if (child == null)
                {
                    continue;
                }
                final String prefix = childBlueprintPrefix(child.getSchematicName());
                if (prefix == null)
                {
                    continue;
                }
                final int level = Math.max(0, child.getBuildingLevel());
                final String target = "trade/byzantine/" + prefix + level + ".blueprint";
                children.add(new Child(child, child.getBlueprintPath(), child.getStructurePack(), target));
            }
            if (children.isEmpty())
            {
                return;
            }

            final MinecraftServer server = main.server;
            final HolderLookup.Provider provider = main.provider;
            CompletableFuture.runAsync(() ->
            {
                for (final Child child : children)
                {
                    try
                    {
                        final String normalized = child.oldPath == null
                            ? "" : child.oldPath.replace('\\', '/');
                        if (PACK.equals(child.pack) && normalized.startsWith("trade/byzantine/")
                            && StructurePacks.getBlueprint(PACK, normalized, provider) != null)
                        {
                            child.ok = true;
                            continue;
                        }
                        child.canFix = StructurePacks.getBlueprint(PACK, child.target, provider) != null;
                    }
                    catch (final Throwable ex)
                    {
                        CaravanMod.LOGGER.warn("[caravan] Failed to check child blueprint '{}'", child.target, ex);
                    }
                }
            }).whenComplete((ignored, ex) ->
            {
                if (ex != null)
                {
                    CaravanMod.LOGGER.warn("[caravan] Child blueprint check failed", ex);
                    return;
                }
                server.execute(() -> applyChildren(main, children));
            });
        }
        catch (final Throwable ex)
        {
            CaravanMod.LOGGER.warn("[caravan] Failed to schedule child blueprint check", ex);
        }
    }

    /** 住宅（residence）→ dorm，卫兵塔（guardtower）→ caravanguard。 */
    private static String childBlueprintPrefix(final String schematicName)
    {
        if (schematicName == null)
        {
            return null;
        }
        return switch (schematicName)
        {
            // 住宅：建筑注册 ID 为 residence（历史名称 home 一并兼容）。
            case "residence", "home" -> "dorm";
            case "guardtower" -> "caravanguard";
            default -> null;
        };
    }

    /** 主线程：应用子建筑修复。 */
    private static void applyChildren(final Snapshot main, final List<Child> children)
    {
        for (final Child child : children)
        {
            try
            {
                if (child.ok || !child.canFix)
                {
                    continue;
                }
                child.building.setStructurePack(PACK);
                child.building.setBlueprintPath(child.target);
                rebuildBlueprintFuture(child.building);
                child.building.markDirty();
                CaravanMod.LOGGER.info("[caravan] Fixed child blueprint path: {} -> {}",
                    child.oldPath, child.target);
            }
            catch (final Throwable ex)
            {
                CaravanMod.LOGGER.warn("[caravan] Failed to apply child blueprint fix for {}", child.target, ex);
            }
        }
    }

    /**
     * 清空并重建建筑缓存的蓝图 future。
     */
    private static void rebuildBlueprintFuture(final IBuilding building)
    {
        try
        {
            final Class<?> providerClass = Class.forName(
                "com.minecolonies.core.colony.buildings.AbstractSchematicProvider");
            final Field futureField = providerClass.getDeclaredField("blueprintFuture");
            futureField.setAccessible(true);
            futureField.set(building, null);

            final Object tileEntity = building.getTileEntity();
            if (tileEntity == null)
            {
                CaravanMod.LOGGER.warn("[caravan] Tile entity missing; blueprint future not rebuilt");
                return;
            }
            final Class<?> teClass = Class.forName(
                "com.minecolonies.core.tileentities.TileEntityColonyBuilding");
            final Method updateMethod = providerClass.getDeclaredMethod(
                "unsafeUpdateTEDataFromSchematic", teClass);
            updateMethod.setAccessible(true);
            updateMethod.invoke(building, tileEntity);
            CaravanMod.LOGGER.info("[caravan] Rebuilt blueprint future for building at {}", building.getPosition());
        }
        catch (final Throwable ex)
        {
            CaravanMod.LOGGER.warn("[caravan] Failed to rebuild blueprint future; falling back", ex);
            try
            {
                if (building instanceof com.minecolonies.core.colony.buildings.AbstractBuildingContainer)
                {
                    ((com.minecolonies.core.colony.buildings.AbstractBuildingContainer) building).safeUpdateTEDataFromSchematic();
                }
                else
                {
                    building.getClass().getMethod("safeUpdateTEDataFromSchematic").invoke(building);
                }
            }
            catch (final Throwable ignored)
            {
                // 无法重建时保持路径已更新，下次加载会重新读取。
            }
        }
    }

    private static void notifyPlayers(final IColony colony, final Component message)
    {
        try
        {
            for (final Player player : colony.getMessagePlayerEntities())
            {
                player.sendSystemMessage(message.copy().withStyle(ChatFormatting.GRAY));
            }
        }
        catch (final Throwable ignored)
        {
            // 没有在线玩家时无需提示。
        }
        CaravanMod.LOGGER.info("[caravan] {}", message.getString());
    }

    /** 主建筑快照。 */
    private static final class Snapshot
    {
        private final BuildingCaravanLeader building;
        private final IColony colony;
        private final String oldPath;
        private final BlockPos position;
        private final BlockPos low;
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final HolderLookup.Provider provider;
        private final MinecraftServer server;
        private volatile boolean valid;
        private volatile String newPath;

        private Snapshot(final BuildingCaravanLeader building, final IColony colony, final String oldPath,
            final BlockPos position, final BlockPos low, final int sizeX, final int sizeY, final int sizeZ,
            final HolderLookup.Provider provider, final MinecraftServer server)
        {
            this.building = building;
            this.colony = colony;
            this.oldPath = oldPath;
            this.position = position;
            this.low = low;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.provider = provider;
            this.server = server;
        }
    }

    /** 子建筑快照。 */
    private static final class Child
    {
        private final IBuilding building;
        private final String oldPath;
        private final String pack;
        private final String target;
        private volatile boolean ok;
        private volatile boolean canFix;

        private Child(final IBuilding building, final String oldPath, final String pack, final String target)
        {
            this.building = building;
            this.oldPath = oldPath;
            this.pack = pack;
            this.target = target;
        }
    }
}

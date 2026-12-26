package com.example.caravan.colony.buildings.modules;

import com.example.caravan.colony.jobs.JobCaravanLeader;
import com.example.caravan.colony.jobs.JobCaravanMember;
import com.example.caravan.config.CaravanConfig;
import com.example.caravan.waystone.WaystoneHelper;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;
import com.minecolonies.api.colony.buildings.modules.IAltersRequiredItems;
import com.minecolonies.api.colony.buildings.modules.ICreatesResolversModule;
import com.minecolonies.api.colony.buildings.modules.IPersistentModule;
import com.minecolonies.api.colony.buildings.modules.ITickingModule;
import com.minecolonies.api.crafting.ItemStorage;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.management.IProviderHandler;
import com.minecolonies.api.colony.requestsystem.factory.IFactoryController;
import com.minecolonies.api.colony.requestsystem.requestable.deliveryman.AbstractDeliverymanRequestable;
import com.minecolonies.api.colony.requestsystem.requestable.deliveryman.Delivery;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolver;
import com.minecolonies.api.colony.requestsystem.resolver.player.IPlayerRequestResolver;
import com.minecolonies.api.colony.requestsystem.resolver.retrying.IRetryingRequestResolver;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.util.constant.TypeConstants;
import com.minecolonies.api.util.ItemStackUtils;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.colony.requestsystem.management.IStandardRequestManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import net.minecraft.world.flag.FeatureFlags;
import net.neoforged.neoforge.items.IItemHandler;
import org.apache.logging.log4j.util.TriConsumer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 商队小屋的交易列表模块（服务端）。
 *
 * <p>保存：</p>
 * <ul>
 *   <li>已记录村民及其全部交易（{@link VillagerTradeEntry}，含模拟经验）；</li>
 *   <li>每个交易条目的执行模式（禁用/单次/重复）与交易数量（1..次数上限），
 *       设置按“村民 UUID + 条目序号”存储——村民重录/升级后，旧设置按条目位置保留，
 *       【重复】条目不会被重置为【禁用】。</li>
 * </ul>
 */
public class CaravanTradeModule extends AbstractBuildingModule
    implements IPersistentModule, ITickingModule, IAltersRequiredItems, ICreatesResolversModule
{
    /** 交易条目的执行模式。 */
    public enum TradeMode
    {
        /** 禁用：AI 完全忽略该交易。 */
        DISABLED,
        /** 单次：完成一次后自动转为禁用。 */
        SINGLE,
        /** 重复：每次出行前重新请求，可反复执行（次数 = 交易数量设置）。 */
        REPEAT,
        /** 按需：响应请求系统对该交易结果物品的缺口，每次出发按缺口执行数次
         *  （村民单次交易上限以下；多个村民出售同一物品时按距离顺序补差价）。 */
        ON_DEMAND
    }

    private static final String TAG_VILLAGERS = "villagers";
    private static final String TAG_MODES = "modes";
    private static final String TAG_QUANTITIES = "quantities";
    private static final String TAG_CUSTOM_NAMES = "customNames";
    private static final String TAG_OFFER_ORDER = "offerOrder";
    private static final String TAG_PLANS = "caravanPlans";

    private final List<VillagerTradeEntry> villagers = new ArrayList<>();
    /** 设置键：村民 UUID + ":" + 条目序号。 */
    private final Map<String, TradeMode> modes = new HashMap<>();
    private final Map<String, Integer> quantities = new HashMap<>();
    private final Map<UUID, String> customNames = new HashMap<>();
    private int waystoneRefreshTicks;
    private int waystoneBatchIndex = -1;
    private int waystoneBatchTicks;
    private static final int WAYSTONE_BATCH_SIZE = 1;
    /**
     *  超过后每殖民地刻传送回领袖旁边。 */
    private static final int MEMBER_TELEPORT_DISTANCE_SQ = 100 * 100;
    /**
     * 商队 resolver 已接手（或即将由扫描器交给它）的请求计划。
     * LinkedHashMap 保持接手顺序；同一物品有多个计划时按该顺序分配小屋库存和出发资源。
     * 计划持久化到模块 NBT，重载后由原生 resolver 分配表继续接管。
     */
    private final Map<IToken<?>, CaravanRequestPlan> plans = new LinkedHashMap<>();
    private boolean resolverRegistered;
    private final Map<String, TradeMode> pendingModes = new HashMap<>();
    private final Map<String, Integer> pendingQuantities = new HashMap<>();
    /**
     *  玩家可在【交易列表】→【总览】中调整；【按需】交易按此顺序分配给请求。 */
    private final List<Integer> offerOrder = new ArrayList<>();
    /**
     *  每次出行后重新创建售出物请求并试图执行（任务：标记为【重复】的交易持续工作）。 */
    private final Map<Integer, RepeatPlan> repeatPlans = new HashMap<>();
    /**
     *  行程进行中售出物可能已被提取到领袖/成员物品栏或成为模拟成果，
     *  此时“售出物不足”是正常状态，模块不得补建运送请求。 */
    private boolean tripActive;
    private static final int MAX_ANCESTOR_DEPTH = 48;
    /** 临时接管诊断：同一请求的判定只记录一次，直到判定结果变化。 */
    private final Map<IToken<?>, String> probeLastDecision = new HashMap<>();
    private int probeHeartbeatTicks;
    private static final int PROBE_HEARTBEAT_INTERVAL = 20;

    /**
     * 商队兜底计划。
     *
     * <p>商队不再创建任何自定义标记请求（M/S）。计划只会对应一个由商队 resolver
     * 真正拥有的原生请求（requestToken）：通常是下放到玩家手中的材料请求；若该材料
     * 没有可交易报价，则是对应顶层成品请求（bypassedCrafting = true）。请求完成后由
     * {@link CaravanTradeRequestResolver#getFollowupRequestForCompletion} 创建原生
     * Delivery 子请求，后续 COMPLETED 完全由 MineColonies 推进。</p>
     */
    public static final class CaravanRequestPlan
    {
        final IToken<?> requestToken;
        /** 该请求所属的最高可交付祖先；用于保证同一条链上先交易材料、后兜底成品。 */
        final IToken<?> topToken;
        final ItemStorage item;
        final int count;
        final List<Integer> tradeIndices;
        final List<Integer> tradeCopies;
        final boolean bypassedCrafting;
        /** 商队交易订单子请求（每个报价分配一个）；它们在请求树中承担可视化与成本推进。 */
        final List<IToken<?>> tradeTasks;
        /** 所有交易订单的成本子请求已满足，商队可以执行这些交易。 */
        boolean active;
        /** 交易已完成、成品已在商队小屋；商队正通过原生 Delivery 交付给原 requester。 */
        boolean delivering;

        CaravanRequestPlan(
            final IToken<?> requestToken,
            final IToken<?> topToken,
            final ItemStorage item,
            final int count,
            final List<Integer> tradeIndices,
            final List<Integer> tradeCopies,
            final List<IToken<?>> tradeTasks,
            final boolean bypassedCrafting,
            final boolean active,
            final boolean delivering)
        {
            this.requestToken = requestToken;
            this.topToken = topToken;
            this.item = item;
            this.count = count;
            this.tradeIndices = List.copyOf(tradeIndices);
            this.tradeCopies = List.copyOf(tradeCopies);
            this.tradeTasks = new ArrayList<>(tradeTasks);
            this.bypassedCrafting = bypassedCrafting;
            this.active = active;
            this.delivering = delivering;
        }
    }

    /** 重复交易执行计划：售出物请求 token（null = 已在仓库/背包，无需请求）、售出物与数量、副本数。 */
    public record RepeatPlan(IToken<?> sellableRequest, ItemStorage sellable, int sellableCount, int copies)
    {
    }

    public List<VillagerTradeEntry> getVillagers()
    {
        return villagers;
    }

    /** 按 UUID 查找已记录的村民（无则返回 null）。 */
    public VillagerTradeEntry findVillager(final UUID villagerId)
    {
        for (final VillagerTradeEntry entry : villagers)
        {
            if (entry.villagerId().equals(villagerId))
            {
                return entry;
            }
        }
        return null;
    }

    /**
     * 同时清除该村民的模式/数量设置并标记建筑为脏（同步给客户端）。
     */
    public void removeVillager(final UUID villagerId)
    {
        villagers.removeIf(entry -> entry.villagerId().equals(villagerId));
        modes.keySet().removeIf(key -> key.startsWith(villagerId + ":"));
        quantities.keySet().removeIf(key -> key.startsWith(villagerId + ":"));
        customNames.remove(villagerId);
        markDirty();
    }

    public void renameVillager(final UUID villagerId, final String name)
    {
        if (findVillager(villagerId) == null)
        {
            return;
        }
        final String trimmed = name != null ? name.trim() : "";
        if (trimmed.isEmpty())
        {
            customNames.remove(villagerId);
        }
        else
        {
            customNames.put(villagerId, trimmed.length() > 32 ? trimmed.substring(0, 32) : trimmed);
        }
        markDirty();
    }

    public String getCustomName(final UUID villagerId)
    {
        return customNames.get(villagerId);
    }

    /**
     * minecolonies 会调用本方法获取“需要保留”的物品——
     * 这里把当前所有已选（非禁用）交易的交易品按总量聚合为保留量，
     * 确保快递员取货后仍留下足够下次商队出发交易的量
     * （玩家也可在【最低存量】标签页额外设置保留量）。
     */
    @Override
    public void alterItemsToBeKept(final TriConsumer<Predicate<ItemStack>, Integer, Boolean> consumer)
    {
        try
        {
            // 即使 CaravanStockModule 的 alterItemsToBeKept 因模块未加载等原因
            // 未被取货机制调用，这里也会保留若干组绿宝石，防止清仓请求把
            // 最后一组绿宝石取走（送达的绿宝石被清走后交易永远无法创建）。
            final CaravanStockModule stockModule = getBuilding() != null
                ? getBuilding().getFirstModuleOccurance(CaravanStockModule.class) : null;
            if (stockModule != null && stockModule.getMinEmeraldStock() > 0)
            {
                final ItemStack emerald = new ItemStack(Items.EMERALD);
                final ItemStorage emeraldKey = new ItemStorage(emerald);
                final int keep = stockModule.getMinEmeraldStock() * CaravanStockModule.EMERALD_PER_STACK;
                consumer.accept(
                    stack -> !stack.isEmpty() && new ItemStorage(stack).equals(emeraldKey),
                    keep,
                    false);
            }
            final Map<ItemStorage, Integer> needed = new HashMap<>();
            for (int flat = 0; flat < getTotalOfferCount(); flat++)
            {
                if (!isAvailable(flat))
                {
                    continue;
                }
                final TradeOfferData offer = getOffer(flat);
                if (offer == null)
                {
                    continue;
                }
                final int copies = getCopiesFor(flat);
                for (final ItemStack cost : offer.costs())
                {
                    needed.merge(new ItemStorage(cost), cost.getCount() * copies, Integer::sum);
                }
            }
            for (final Map.Entry<ItemStorage, Integer> entry : needed.entrySet())
            {
                final ItemStorage storage = entry.getKey();
                consumer.accept(
                    stack -> !stack.isEmpty() && new ItemStorage(stack).equals(storage),
                    entry.getValue(),
                    false);
            }
            // 必须保留在小屋存储中——否则快递员取货会把已带回的部分成果收走，
            // 导致请求永远凑不齐（如请求 5 个书架、一次只带回 2 个，需保留到 5 个后
            // 一起提交给请求系统）。
            final Map<ItemStorage, Integer> demand = getOnDemandDemand();
            for (final Map.Entry<ItemStorage, Integer> entry : demand.entrySet())
            {
                final ItemStorage storage = entry.getKey();
                consumer.accept(
                    stack -> !stack.isEmpty() && new ItemStorage(stack).equals(storage),
                    entry.getValue(),
                    false);
            }
        }
        catch (final Exception ignored)
        {
            // 数据未就绪时不保留额外物品。
        }
    }

    /** 所有村民的交易条目总数（平铺后的全局索引范围）。 */
    public int getTotalOfferCount()
    {
        int count = 0;
        for (final VillagerTradeEntry entry : villagers)
        {
            count += entry.offers().size();
        }
        return count;
    }

    /** 平铺索引 → {村民列表下标, 条目序号}。 */
    private int[] resolveOffer(final int flatIndex)
    {
        int remaining = flatIndex;
        for (int vi = 0; vi < villagers.size(); vi++)
        {
            final int size = villagers.get(vi).offers().size();
            if (remaining < size)
            {
                return new int[] {vi, remaining};
            }
            remaining -= size;
        }
        return null;
    }

    private static String settingKey(final UUID villagerId, final int offerIndex)
    {
        return villagerId + ":" + offerIndex;
    }

    public VillagerTradeEntry getVillagerForOffer(final int flatIndex)
    {
        final int[] resolved = resolveOffer(flatIndex);
        return resolved != null ? villagers.get(resolved[0]) : null;
    }

    public TradeOfferData getOffer(final int flatIndex)
    {
        final int[] resolved = resolveOffer(flatIndex);
        return resolved != null ? villagers.get(resolved[0]).offers().get(resolved[1]) : null;
    }

    public BlockPos getOfferWorkstation(final int flatIndex)
    {
        final VillagerTradeEntry entry = getVillagerForOffer(flatIndex);
        return entry != null ? entry.workstationPos() : null;
    }

    /** 查询某交易条目的执行模式（缺省禁用）。 */
    public TradeMode getMode(final int flatIndex)
    {
        final int[] resolved = resolveOffer(flatIndex);
        if (resolved == null)
        {
            return TradeMode.DISABLED;
        }
        return modes.getOrDefault(
            settingKey(villagers.get(resolved[0]).villagerId(), resolved[1]), TradeMode.DISABLED);
    }

    /** 查询某交易条目的交易数量（缺省 1）。 */
    public int getQuantity(final int flatIndex)
    {
        final int[] resolved = resolveOffer(flatIndex);
        if (resolved == null)
        {
            return 1;
        }
        return quantities.getOrDefault(
            settingKey(villagers.get(resolved[0]).villagerId(), resolved[1]), 1);
    }

    /** 设置交易数量（钳制在 1..该交易最大可用次数；GUI 退出生效，先进入待应用队列）。 */
    public void setQuantity(final int flatIndex, final int quantity)
    {
        final int[] resolved = resolveOffer(flatIndex);
        if (resolved == null)
        {
            return;
        }
        final VillagerTradeEntry entry = villagers.get(resolved[0]);
        final int max = Math.max(1, entry.offers().get(resolved[1]).maxUses());
        pendingQuantities.put(settingKey(entry.villagerId(), resolved[1]),
            Math.max(1, Math.min(quantity, max)));
    }

    /**
     * 一次性应用待调整的交易模式与数量（超过“小屋等级×2”上限的激活变更被拒绝），
     * 之后商队 AI 才会按新列表创建订单。
     */
    public void applyPendingChanges()
    {
        boolean changed = false;
        for (final Map.Entry<String, TradeMode> entry : pendingModes.entrySet())
        {
            final TradeMode next = entry.getValue();
            if (next != TradeMode.DISABLED && getNonDisabledCount() >= getMaxSelection())
            {
                continue; // 超过上限的激活变更拒绝。
            }
            modes.put(entry.getKey(), next);
            changed = true;
        }
        for (final Map.Entry<String, Integer> entry : pendingQuantities.entrySet())
        {
            quantities.put(entry.getKey(), entry.getValue());
            changed = true;
        }
        pendingModes.clear();
        pendingQuantities.clear();
        if (changed)
        {
            markDirty();
        }
    }

    /** 是否为可用（非禁用）交易。 */
    public boolean isAvailable(final int flatIndex)
    {
        return getMode(flatIndex) != TradeMode.DISABLED;
    }

    /** 循环切换模式：禁用 → 单次 → 按需 → 重复 → 禁用（GUI 退出生效，先进入待应用队列）。 */
    public TradeMode cycleMode(final int flatIndex)
    {
        final int[] resolved = resolveOffer(flatIndex);
        if (resolved == null)
        {
            return TradeMode.DISABLED;
        }
        final String key = settingKey(villagers.get(resolved[0]).villagerId(), resolved[1]);
        // 避免调整过程中商队反复创建/取消订单。
        final TradeMode current = pendingModes.getOrDefault(key, modes.getOrDefault(key, TradeMode.DISABLED));
        final TradeMode next = switch (current)
        {
            case DISABLED -> TradeMode.SINGLE;
            case SINGLE -> TradeMode.ON_DEMAND;
            case ON_DEMAND -> TradeMode.REPEAT;
            case REPEAT -> TradeMode.DISABLED;
        };
        pendingModes.put(key, next);
        return next;
    }

    /**
     * 最大可选（非禁用）交易数 = 设置项「每级小屋可启用的交易数量」× 小屋等级。
     * 设置项为 0 时表示无限制（返回 {@link Integer#MAX_VALUE}）。
     *
     * <p>该值是"能再开启多少"的上限：玩家把设置调小后，已经启用的交易不会被取消，
     * 只是无法再开启新交易，直到手动关闭到低于上限为止。</p>
     */
    public int getMaxSelection()
    {
        return CaravanConfig.maxSelectionsForLevel(getBuilding().getBuildingLevel());
    }

    /** 当前非禁用（已选择）的交易条目数。 */
    public int getNonDisabledCount()
    {
        return getAvailableOffers().size();
    }

    /** 所有可用（非禁用）交易条目的索引，升序排列。 */
    public List<Integer> getAvailableOffers()
    {
        final List<Integer> result = new ArrayList<>();
        int flat = 0;
        for (final VillagerTradeEntry entry : villagers)
        {
            for (int i = 0; i < entry.offers().size(); i++)
            {
                if (isAvailable(flat))
                {
                    result.add(flat);
                }
                flat++;
            }
        }
        return result;
    }

    public List<Integer> getAvailableOffersInOrder()
    {
        if (offerOrder.isEmpty())
        {
            return getAvailableOffers();
        }
        final List<Integer> result = new ArrayList<>();
        final Set<Integer> available = new HashSet<>(getAvailableOffers());
        for (final int idx : offerOrder)
        {
            if (available.contains(idx) && !result.contains(idx))
            {
                result.add(idx);
            }
        }
        for (final int idx : getAvailableOffers())
        {
            if (!result.contains(idx))
            {
                result.add(idx);
            }
        }
        return result;
    }

    private void ensureOfferOrder()
    {
        final List<Integer> defaultOrder = getAvailableOffers();
        if (offerOrder.isEmpty())
        {
            offerOrder.addAll(defaultOrder);
            return;
        }
        offerOrder.removeIf(idx -> !defaultOrder.contains(idx));
        for (final int idx : defaultOrder)
        {
            if (!offerOrder.contains(idx))
            {
                offerOrder.add(idx);
            }
        }
    }

    public void moveOffer(final int flatIndex, final boolean up)
    {
        ensureOfferOrder();
        final int index = offerOrder.indexOf(flatIndex);
        if (index < 0)
        {
            return;
        }
        final int target = up ? index - 1 : index + 1;
        if (target < 0 || target >= offerOrder.size())
        {
            return;
        }
        Collections.swap(offerOrder, index, target);
        markDirty();
    }

    /** 查询当前激活交易顺序列表（供客户端【总览】窗口显示）。 */
    public List<Integer> getOfferOrder()
    {
        ensureOfferOrder();
        return offerOrder;
    }

    /**
     * 有非按需的激活交易，或按需交易存在实际请求缺口。
     * 避免按需交易在无缺口时让商队空转。
     */
    public boolean hasWorkableOffers()
    {
        // 否则只设置最低存量（未开启任何交易、也没有外部请求）时，
        // 商队 AI 永远不会进入备货流程，存量补充交易无法创建。
        if (emeraldStockGap() > 0)
        {
            return true;
        }
        final Map<ItemStorage, Integer> demand = getOnDemandDemand();
        for (int flat = 0; flat < getTotalOfferCount(); flat++)
        {
            final TradeMode mode = getMode(flat);
            if (mode == TradeMode.DISABLED)
            {
                continue;
            }
            if (mode != TradeMode.ON_DEMAND)
            {
                return true;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer != null && demand.getOrDefault(new ItemStorage(offer.result()), 0) > 0)
            {
                return true;
            }
        }
        return false;
    }

    /** 行程副本数：非禁用交易按【交易数量】设置执行（1..次数上限）。 */
    public int getCopiesFor(final int flatIndex)
    {
        // 此处返回 0（避免备货/保留逻辑按固定数量处理）。
        if (getMode(flatIndex) == TradeMode.ON_DEMAND)
        {
            return 0;
        }
        final TradeOfferData offer = getOffer(flatIndex);
        final int max = offer != null ? Math.max(1, offer.maxUses()) : 1;
        return Math.max(1, Math.min(getQuantity(flatIndex), max));
    }

    /**
     * 当前仍等待商队交易的计划物品缺口，供 AI/保留量逻辑使用。
     * 已进入原生 Delivery followup 阶段的计划不再保留（快递员需要从小屋取走它们）。
     */
    public Map<ItemStorage, Integer> getOnDemandDemand()
    {
        final Map<ItemStorage, Integer> demand = new HashMap<>();
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (!plan.active || plan.delivering)
            {
                continue;
            }
            demand.merge(plan.item, plan.count, Integer::sum);
        }
        return demand;
    }

    /** 本模块作为建筑的请求解析方，返回商队小屋的自定义 resolver。 */
    @Override
    public List<IRequestResolver<?>> createResolvers()
    {
        try
        {
            final ILocation location = getBuilding().getRequester().getLocation();
            final IToken<?> token = getBuilding().getColony().getRequestManager()
                .getFactoryController().getNewInstance(TypeConstants.ITOKEN);
            return List.of(new CaravanTradeRequestResolver(location, token));
        }
        catch (final Exception ignored)
        {
            // 请求系统未就绪时不注册解析方。
            return List.of();
        }
    }

    /**
     * 注意：请求可能是 {@link RequestTag}（按 tag 请求，getResult 为空），
     * 因此必须用 deliverable.matches(offer.result()) 而非比较 result。
     */
    public boolean hasOnDemandOfferFor(final IDeliverable deliverable)
    {
        for (int flat = 0; flat < getTotalOfferCount(); flat++)
        {
            if (getMode(flat) != TradeMode.ON_DEMAND)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer != null && deliverable.matches(offer.result()))
            {
                return true;
            }
        }
        return false;
    }

    public ItemStack findOnDemandResultFor(final IDeliverable deliverable)
    {
        for (int flat = 0; flat < getTotalOfferCount(); flat++)
        {
            if (getMode(flat) != TradeMode.ON_DEMAND)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer != null && deliverable.matches(offer.result()))
            {
                return offer.result();
            }
        }
        return ItemStack.EMPTY;
    }

    /**
     * 按交易分配规则模拟（每次交易获得 result.getCount() 个成果，受单次交易上限约束，
     * 多个村民出售同一物品时按距离顺序依次分配）。
     */
    public int tradeCountForResult(final ItemStack result, final int count)
    {
        int remaining = count;
        int trades = 0;
        for (int flat = 0; flat < getTotalOfferCount() && remaining > 0; flat++)
        {
            if (getMode(flat) != TradeMode.ON_DEMAND)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer == null || !ItemStackUtils.compareItemStacksIgnoreStackSize(offer.result(), result))
            {
                continue;
            }
            final int perTrade = Math.max(1, offer.result().getCount());
            final int neededTrades = (remaining + perTrade - 1) / perTrade;
            // 出行之间刷新），例如请求 256 雕纹石砖、每次交易 4 个 → 显示 64 次
            // （旧实现受 maxUses=16 截断，错误显示 16 次）。
            trades += neededTrades;
            remaining -= neededTrades * perTrade;
        }
        return Math.max(1, trades);
    }

    /**
     * 当前商队需要执行的交易（商队兜底计划优先，其次重复交易与绿宝石存量补充）。
     *
     * <p>与旧实现最大的不同：商队不会再为请求创建“售出物”子请求。商队 resolver 接手请求后，
     * AI 通过本方法拿到需要交易的报价，并像普通备货一样用原生 Stack 请求向小屋补齐交易成本。</p>
     */
    public List<Integer> getCurrentTradeIndices()
    {
        final List<Integer> result = new ArrayList<>();
        final Map<ItemStorage, Integer> reservedInHut = new HashMap<>();
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (!plan.active || plan.delivering)
            {
                continue;
            }
            // 同一物品有多个计划时，按接手顺序分配小屋中已有的成品；已经够数的计划不再出发。
            final int have = countInHut(plan.item.getItemStack());
            final int alreadyReserved = reservedInHut.getOrDefault(plan.item, 0);
            if (have - alreadyReserved >= plan.count)
            {
                reservedInHut.put(plan.item, alreadyReserved + plan.count);
                continue;
            }
            for (final int idx : plan.tradeIndices)
            {
                final TradeOfferData offer = getOffer(idx);
                if (offer == null || !ItemStackUtils.compareItemStacksIgnoreStackSize(
                    offer.result(), plan.item.getItemStack()))
                {
                    continue;
                }
                if (!result.contains(idx))
                {
                    result.add(idx);
                }
            }
        }
        // 重复/单次交易计划：售出物已齐备时可执行。存在商队保底计划时，只有
        // 能产出计划交易所需成本的重复交易才同时执行，避免抢占商队要用的交易次数。
        for (final Map.Entry<Integer, RepeatPlan> entry : new ArrayList<>(repeatPlans.entrySet()))
        {
            if (plans.isEmpty() || repeatPlanProducesRequestSellable(entry.getKey()))
            {
                final RepeatPlan plan = entry.getValue();
                if (plan.sellable() != null
                    && countAvailableAnywhere(plan.sellable().getItemStack()) >= plan.sellableCount())
                {
                    if (!result.contains(entry.getKey()))
                    {
                        result.add(entry.getKey());
                    }
                }
            }
        }
        // 存量补充：小屋绿宝石低于最低存量时，产出绿宝石的交易按【总览】优先级分摊。
        int emeraldRemaining = emeraldStockGap();
        if (emeraldRemaining > 0)
        {
            for (final int flat : getAvailableOffersInOrder())
            {
                if (emeraldRemaining <= 0)
                {
                    break;
                }
                final TradeOfferData offer = getOffer(flat);
                if (offer == null || offer.result().getItem() != Items.EMERALD)
                {
                    continue;
                }
                final int perTrade = Math.max(1, offer.result().getCount());
                final int needed = (emeraldRemaining + perTrade - 1) / perTrade;
                final int alloc = Math.min(needed, Math.max(1, offer.maxUses()));
                if (alloc <= 0)
                {
                    continue;
                }
                result.add(flat);
                emeraldRemaining -= alloc * perTrade;
            }
        }
        return result;
    }

    private boolean repeatPlanProducesRequestSellable(final int flatIndex)
    {
        if (plans.isEmpty())
        {
            return true;
        }
        final TradeOfferData offer = getOffer(flatIndex);
        if (offer == null)
        {
            return false;
        }
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (!plan.active || plan.delivering)
            {
                continue;
            }
            for (final int idx : plan.tradeIndices)
            {
                final TradeOfferData trade = getOffer(idx);
                if (trade == null)
                {
                    continue;
                }
                for (final ItemStack cost : trade.costs())
                {
                    if (ItemStackUtils.compareItemStacksIgnoreStackSize(cost, offer.result()))
                    {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 某个报价在本次行程中的副本数。
     * 商队兜底计划使用接手时分配的副本数，交易成本由 AI 的原生备货请求补齐。
     */
    public int getCurrentTradeCopies(final int flatIndex)
    {
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (!plan.active || plan.delivering)
            {
                continue;
            }
            final int at = plan.tradeIndices.indexOf(flatIndex);
            if (at >= 0)
            {
                final TradeOfferData offer = getOffer(flatIndex);
                if (offer != null && ItemStackUtils.compareItemStacksIgnoreStackSize(
                    offer.result(), plan.item.getItemStack()))
                {
                    return Math.max(1, plan.tradeCopies.get(at));
                }
            }
        }
        final RepeatPlan plan = repeatPlans.get(flatIndex);
        if (plan != null)
        {
            final TradeOfferData offer = getOffer(flatIndex);
            final int cap = offer != null ? Math.max(1, offer.maxUses()) : Integer.MAX_VALUE;
            return Math.max(1, Math.min(plan.copies(), cap));
        }
        final int emeraldGap = emeraldStockGap();
        if (emeraldGap > 0)
        {
            int remaining = emeraldGap;
            for (final int flat : getAvailableOffersInOrder())
            {
                if (remaining <= 0)
                {
                    break;
                }
                final TradeOfferData offer = getOffer(flat);
                if (offer == null || offer.result().getItem() != Items.EMERALD)
                {
                    continue;
                }
                final int perTrade = Math.max(1, offer.result().getCount());
                final int needed = (remaining + perTrade - 1) / perTrade;
                final int alloc = Math.min(needed, Math.max(1, offer.maxUses()));
                if (flat == flatIndex)
                {
                    return Math.max(1, alloc);
                }
                remaining -= alloc * perTrade;
            }
        }
        return 1;
    }

    private int emeraldStockGap()
    {
        final CaravanStockModule stockModule = getBuilding() != null
            ? getBuilding().getFirstModuleOccurance(CaravanStockModule.class) : null;
        if (stockModule == null || stockModule.getMinEmeraldStock() <= 0)
        {
            return 0;
        }
        final ItemStack emerald = new ItemStack(Items.EMERALD);
        final int target = stockModule.getMinEmeraldStock() * CaravanStockModule.EMERALD_PER_STACK;
        return Math.max(0, target - countAvailableAnywhere(emerald));
    }

    /**
     * 每次出行后重新创建请求并试图执行；若小屋/商队物品栏已有相应售出物，
     * 则不创建请求，直接进入可执行状态。
     */
    private void ensureRepeatTradePlans()
    {
        final IRequestManager manager = getBuilding() != null && getBuilding().getColony() != null
            ? getBuilding().getColony().getRequestManager() : null;
        if (manager == null)
        {
            return;
        }
        for (final int flat : getAvailableOffersInOrder())
        {
            if (getMode(flat) != TradeMode.REPEAT)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer == null || offer.costs().isEmpty())
            {
                continue;
            }
            final int copies = Math.max(1, getCopiesFor(flat));
            final ItemStack sellable = offer.costs().get(0);
            // 手动设置交易次数) × 单次成本。
            final int perTrade = Math.max(1, sellable.getCount());
            final int maxTrades = Math.min(Math.max(1, offer.maxUses()), copies);
            final int sellableCount = perTrade * maxTrades;
            final int minCount = Math.max(1, perTrade);
            final RepeatPlan existing = repeatPlans.get(flat);
            if (existing != null && existing.sellableRequest() != null)
            {
                final IRequest<?> request = manager.getRequestForToken(existing.sellableRequest());
                if (request != null && isRequestOpen(request.getState()))
                {
                    continue; // 售出物运送中。
                }
                repeatPlans.remove(flat); // 请求已结束（送达/取消）→ 重新评估。
            }
            if (countAvailableAnywhere(sellable) >= sellableCount)
            {
                repeatPlans.put(flat, new RepeatPlan(null, new ItemStorage(sellable), sellableCount, copies));
                continue;
            }
            final IToken<?> token = manager.createAndAssignRequest(getBuilding().getRequester(),
                new com.minecolonies.api.colony.requestsystem.requestable.Stack(
                    sellable.copyWithCount(1), sellableCount, minCount));
            repeatPlans.put(flat, new RepeatPlan(token, new ItemStorage(sellable), sellableCount, copies));
        }
        repeatPlans.keySet().removeIf(flat -> getMode(flat) != TradeMode.REPEAT);
    }

    private static boolean isRequestOpen(final RequestState state)
    {
        return state != RequestState.COMPLETED
            && state != RequestState.CANCELLED
            && state != RequestState.OVERRULED
            && state != RequestState.FAILED;
    }

    /** 交易完成后调用：【单次】转为【禁用】，【重复】保持不变。 */
    public void markCompleted(final int flatIndex)
    {
        if (getMode(flatIndex) == TradeMode.SINGLE)
        {
            final int[] resolved = resolveOffer(flatIndex);
            if (resolved != null)
            {
                modes.put(settingKey(villagers.get(resolved[0]).villagerId(), resolved[1]), TradeMode.DISABLED);
                markDirty();
            }
        }
    }

    public int getOnDemandEntryCount()
    {
        return plans.size();
    }

    public int getRepeatPlanCount()
    {
        return repeatPlans.size();
    }

    public int getEmeraldStockGapForDebug()
    {
        return emeraldStockGap();
    }

    public void setTripActive(final boolean active)
    {
        tripActive = active;
    }

    public boolean hasPendingOnDemandRequests()
    {
        return !plans.isEmpty();
    }

    /** 只有商队扫描器已为该请求建立计划的 token 才允许商队 resolver 接手。 */
    public boolean isCaravanCandidate(final IToken<?> token)
    {
        return plans.containsKey(token);
    }

    public ItemStack findProductionResultFor(final IDeliverable deliverable)
    {
        for (int flat = 0; flat < getTotalOfferCount(); flat++)
        {
            final TradeMode mode = getMode(flat);
            if (mode != TradeMode.REPEAT && mode != TradeMode.ON_DEMAND)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer != null && deliverable.matches(offer.result()))
            {
                return offer.result();
            }
        }
        return ItemStack.EMPTY;
    }

    /** “【商队】已接到来自[XXX]的[YYY×Z]请求。” */
    public void broadcastAccepted(final IRequestManager manager, final IToken<?> originalToken)
    {
        try
        {
            final IRequest<?> request = manager.getRequestForToken(originalToken);
            final CaravanRequestPlan plan = plans.get(originalToken);
            if (request == null || plan == null)
            {
                return;
            }
            broadcast(Component.translatable("com.caravan.chat.accepted",
                requesterName(manager, request), plan.item.getItemStack().getHoverName().getString(), plan.count));
        }
        catch (final Exception ignored)
        {
            // 通报失败不影响核心功能。
        }
    }

    /** “【商队】来自[XXX]的[YYY×Z]请求已完成。” */
    public void broadcastCompleted(final IRequestManager manager, final IToken<?> originalToken)
    {
        try
        {
            final IRequest<?> request = manager.getRequestForToken(originalToken);
            final CaravanRequestPlan plan = plans.get(originalToken);
            if (request == null || plan == null)
            {
                return;
            }
            broadcast(Component.translatable("com.caravan.chat.completed",
                requesterName(manager, request), plan.item.getItemStack().getHoverName().getString(), plan.count));
        }
        catch (final Exception ignored)
        {
            // 通报失败不影响核心功能。
        }
    }

    /** 请求来源建筑名称（取不到时返回“未知建筑”）。 */
    private static String requesterName(final IRequestManager manager, final IRequest<?> request)
    {
        try
        {
            final BlockPos pos = request.getRequester().getLocation().getInDimensionLocation();
            final IBuilding building = manager.getColony().getServerBuildingManager()
                .getBuilding(pos, IBuilding.class);
            if (building != null && building.getBuildingType() != null)
            {
                return Component.translatable(building.getBuildingType().getTranslationKey()).getString();
            }
        }
        catch (final Exception ignored)
        {
            // 名称获取失败时回退。
        }
        return "?";
    }

    /** 广播一条系统消息给殖民地当前在线玩家。 */
    private void broadcast(final Component component)
    {
        try
        {
            if (getBuilding() == null || getBuilding().getColony() == null)
            {
                return;
            }
            final Level world = getBuilding().getColony().getWorld();
            if (world instanceof ServerLevel serverLevel)
            {
                for (final ServerPlayer player : serverLevel.players())
                {
                    player.displayClientMessage(component, false);
                }
            }
        }
        catch (final Exception ignored)
        {
            // 广播失败不影响核心功能。
        }
    }

    /** 统计某物品在小屋存储与商队全部在编市民背包中的总数量（仅用于 REPEAT/存量逻辑）。 */
    private int countAvailableAnywhere(final ItemStack item)
    {
        int count = 0;
        try
        {
            final IItemHandler hut = getBuilding() != null ? getBuilding().getItemHandlerCap((net.minecraft.core.Direction) null) : null;
            if (hut != null)
            {
                count += countInHandler(hut, new ItemStorage(item));
            }
            for (final WorkerBuildingModule workerModule : getBuilding().getModulesByType(WorkerBuildingModule.class))
            {
                for (final ICitizenData citizen : workerModule.getAssignedCitizen())
                {
                    final var entity = citizen.getEntity().orElse(null);
                    if (entity == null)
                    {
                        continue;
                    }
                    for (int slot = 0; slot < entity.getInventoryCitizen().getSlots(); slot++)
                    {
                        final ItemStack stack = entity.getInventoryCitizen().getStackInSlot(slot);
                        if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, item))
                        {
                            count += stack.getCount();
                        }
                    }
                }
            }
        }
        catch (final Exception ignored)
        {
            // 数据未就绪时按 0 处理。
        }
        return count;
    }

    /** 商队保底请求的交付只认小屋实际到货，不包含领袖/成员背包里的物品。 */
    private int countInHut(final ItemStack item)
    {
        try
        {
            final IItemHandler hut = getBuilding() != null
                ? getBuilding().getItemHandlerCap((net.minecraft.core.Direction) null) : null;
            return hut != null ? countInHandler(hut, new ItemStorage(item)) : 0;
        }
        catch (final Exception ignored)
        {
            // 数据未就绪时按 0 处理。
        }
        return 0;
    }

    private static int countInHandler(final IItemHandler handler, final ItemStorage item)
    {
        int count = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++)
        {
            final ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && new ItemStorage(stack).equals(item))
            {
                count += stack.getCount();
            }
        }
        return count;
    }

    // ---------------------------------------------------------------------
    // 商队兜底接管：原生请求树规划
    // ---------------------------------------------------------------------

    private record TopDeliverable(IToken<?> token, IDeliverable deliverable)
    {
    }

    /**
     * 玩家解析方持有的、仍处于可重分配状态的 IDeliverable 请求；排除商队小屋自己发出的请求。
     */
    private boolean isPlayerFallbackRequest(final IRequest<?> request, final BlockPos hutPos)
    {
        if (request == null || request.getRequester() == null
            || !(request.getRequest() instanceof IDeliverable))
        {
            return false;
        }
        final RequestState state = request.getState();
        if (state != RequestState.ASSIGNED && state != RequestState.IN_PROGRESS)
        {
            return false;
        }
        return !isHutRequester(request, hutPos);
    }

    private boolean isHutRequester(final IRequest<?> request, final BlockPos hutPos)
    {
        try
        {
            return hutPos != null && request.getRequester() != null
                && request.getRequester().getLocation().getInDimensionLocation().equals(hutPos);
        }
        catch (final Exception ignored)
        {
            return false;
        }
    }

    /**
     * 沿原生父链找到最高的 IDeliverable 请求。
     * 对研究费用这类非 IDeliverable 主请求下的 Stack，最高的 IDeliverable 就是大学发出的费用请求；
     * 对工匠的原生材料链，最高层是原始气泡请求（Requester 为真正需要该产物的建筑）。
     */
    private TopDeliverable findTopDeliverable(final IRequestManager manager, final IRequest<?> request)
    {
        TopDeliverable top = null;
        IRequest<?> current = request;
        int depth = 0;
        while (current != null && depth++ < MAX_ANCESTOR_DEPTH)
        {
            if (current.getRequest() instanceof IDeliverable deliverable)
            {
                top = new TopDeliverable(current.getId(), deliverable);
            }
            if (!current.hasParent())
            {
                break;
            }
            current = manager.getRequestForToken(current.getParent());
        }
        return top;
    }

    /**
     * 为原生 IDeliverable 请求分配【按需】交易。只使用 ON_DEMAND 报价（REPEAT 仍由独立的重复交易功能处理）。
     * 必须能够凑足整个请求数量，否则返回 null，让请求继续留在玩家手上。
     */
    private CaravanRequestPlan buildPlanFor(
        final IToken<?> requestToken,
        final IToken<?> topToken,
        final IDeliverable deliverable,
        final boolean bypassedCrafting)
    {
        int remaining = Math.max(1, deliverable.getCount());
        final List<Integer> indices = new ArrayList<>();
        final List<Integer> copies = new ArrayList<>();
        ItemStack result = ItemStack.EMPTY;
        for (final int flat : getAvailableOffersInOrder())
        {
            if (remaining <= 0)
            {
                break;
            }
            if (getMode(flat) != TradeMode.ON_DEMAND)
            {
                continue;
            }
            final TradeOfferData offer = getOffer(flat);
            if (offer == null || offer.result().isEmpty() || !deliverable.matches(offer.result()))
            {
                continue;
            }
            final int perTradeOut = Math.max(1, offer.result().getCount());
            final int neededTrades = (remaining + perTradeOut - 1) / perTradeOut;
            final int cap = Math.max(1, offer.maxUses());
            final int alloc = Math.min(neededTrades, cap);
            if (alloc <= 0)
            {
                continue;
            }
            if (result.isEmpty())
            {
                result = offer.result().copyWithCount(1);
            }
            indices.add(flat);
            copies.add(alloc);
            remaining -= alloc * perTradeOut;
        }
        if (result.isEmpty() || remaining > 0)
        {
            return null;
        }
        return new CaravanRequestPlan(requestToken, topToken, new ItemStorage(result),
            Math.max(1, deliverable.getCount()), indices, copies, List.of(), bypassedCrafting, false, false);
    }

    /** 该顶层请求下是否已有商队计划（直接交易缺料的计划或兜底成品的计划）。 */
    private boolean hasPlanUnderTop(final IToken<?> topToken)
    {
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (plan.topToken.equals(topToken))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isFinishedState(final RequestState state)
    {
        return state == RequestState.COMPLETED || state == RequestState.CANCELLED || state == RequestState.FAILED
            || state == RequestState.OVERRULED || state == RequestState.RECEIVED;
    }

    /**
     * 检查顶层请求下是否存在不经过“玩家手中且不可交易缺料”的其它仍开放分支。
     * 例如 c2 还在仓库快递/重试解析方处理，而 c3 已下放玩家且不可交易：
     * 此时应等待 c2 的原生流程结束，而不是立刻取消整条链去交易成品 M。
     *
     * @param blockedPath 从顶层直接子请求到各个玩家手中不可交易叶子的路径（含叶子，不含顶层）
     */
    private boolean hasOpenSideBranch(
        final IRequestManager manager,
        final IToken<?> parentToken,
        final Set<IToken<?>> blockedPath)
    {
        final IRequest<?> parent = manager.getRequestForToken(parentToken);
        if (parent == null)
        {
            return false;
        }
        for (final IToken<?> childToken : parent.getChildren())
        {
            final IRequest<?> child = manager.getRequestForToken(childToken);
            if (child == null)
            {
                continue;
            }
            if (!blockedPath.contains(childToken) && !isFinishedState(child.getState()))
            {
                return true;
            }
            if (blockedPath.contains(childToken) && hasOpenSideBranch(manager, childToken, blockedPath))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * 把一个玩家解析方持有的请求通过原生 reassign 交给商队 resolver。
     * 仅在 resolver 真正接手（plan.active）后视为成功。
     */
    private boolean tryTakeOver(final IRequestManager manager, final IRequest<?> request, final CaravanRequestPlan plan)
    {
        plans.put(request.getId(), plan);
        try
        {
            final IToken<?> assigned = manager.reassignRequest(request.getId(), Collections.emptyList());
            // 接手成功的标志：主请求已由商队 resolver 持有，并且 attemptResolveRequest 已创建交易订单子请求。
            // 注意 plan.active 现在表示“所有交易订单的成本已满足、可以出发交易”，不是“已接手”。
            if (!plan.tradeTasks.isEmpty() && manager.getResolverForRequest(request.getId()) instanceof CaravanTradeRequestResolver)
            {
                com.example.caravan.CaravanMod.LOGGER.info(
                    "CaravanProbe: reassign OK req={} item={} trades={} assigned={} tradeTasks={}",
                    request.getId(), plan.item.getItemStack(), plan.tradeIndices, assigned, plan.tradeTasks);
                return true;
            }
            plans.remove(request.getId(), plan);
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: reassign FAILED req={} item={} assigned={} (plan not activated by resolver)",
                request.getId(), plan.item.getItemStack(), assigned);
            return false;
        }
        catch (final Exception ex)
        {
            plans.remove(request.getId(), plan);
            com.example.caravan.CaravanMod.LOGGER.warn(
                "CaravanProbe: reassign EXCEPTION req={} item={}",
                String.valueOf(request.getId()), plan.item.getItemStack(), ex);
            return false;
        }
    }

    private void probeDecision(final IToken<?> token, final String decision)
    {
        final String previous = probeLastDecision.put(token, decision);
        if (!decision.equals(previous))
        {
            com.example.caravan.CaravanMod.LOGGER.info("CaravanProbe: req={} {}", token, decision);
        }
    }

    private static String probeDeliverable(final IDeliverable deliverable)
    {
        try
        {
            final ItemStack result = deliverable.getResult();
            return (result.isEmpty() ? "tag/empty" : result.getItem().toString())
                + " count=" + deliverable.getCount() + " min=" + deliverable.getMinimumCount();
        }
        catch (final Exception ex)
        {
            return deliverable.getClass().getSimpleName() + " count=" + deliverable.getCount();
        }
    }

    /**
     * 每殖民地刻扫描一次“玩家兜底”解析方（StandardPlayerRequestResolver + RetryingRequestResolver）。
     * MineColonies 的请求 UI 会把两者都显示为 Player：前者是真正下放到玩家，
     * 后者是原生重试队列；两者都不属于能完成请求的仓库/工匠等解析方。
     * <ol>
     *   <li>第一轮：玩家手里的请求本身有按需报价 → 直接交易该请求（典型的缺料叶子 c2）；</li>
     *   <li>第二轮：玩家手里的请求无可交易项，但其顶层 IDeliverable 祖先（成品 M）有按需报价，
     *       且该祖先下当前没有可交易缺料的计划 → 用原生取消/重分配把顶层请求交给商队，直接交易成品。</li>
     * </ol>
     * 仓库/工匠/生产解析方仍持有的请求不会出现在这里。
     */
    private void scanFallbackResolverRequests(final IRequestManager manager)
    {
        try
        {
            final BlockPos hutPos = getBuilding() != null ? getBuilding().getPosition() : null;
            final List<IToken<?>> playerTokens = new ArrayList<>(manager.getPlayerResolver().getAllAssignedRequests());
            final List<IToken<?>> retryingTokens = new ArrayList<>(manager.getRetryingRequestResolver().getAllAssignedRequests());
            final List<IToken<?>> fallbackTokens = new ArrayList<>();
            final Map<IToken<?>, String> fallbackSource = new HashMap<>();
            for (final IToken<?> token : playerTokens)
            {
                if (!fallbackTokens.contains(token))
                {
                    fallbackTokens.add(token);
                    fallbackSource.put(token, "Player");
                }
            }
            for (final IToken<?> token : retryingTokens)
            {
                if (!fallbackTokens.contains(token))
                {
                    fallbackTokens.add(token);
                    fallbackSource.put(token, "Retrying");
                }
            }
            probeHeartbeatTicks++;
            if (probeHeartbeatTicks >= PROBE_HEARTBEAT_INTERVAL)
            {
                probeHeartbeatTicks = 0;
                if (!fallbackTokens.isEmpty() || !plans.isEmpty())
                {
                    com.example.caravan.CaravanMod.LOGGER.info(
                        "CaravanProbe: scan Player={} Retrying={} fallback={} plans={} activePlans={}",
                        playerTokens.size(), retryingTokens.size(), fallbackTokens.size(), plans.size(),
                        plans.values().stream().filter(p -> p.active).count());
                }
            }

            for (final IToken<?> token : fallbackTokens)
            {
                if (plans.containsKey(token))
                {
                    continue;
                }
                final IRequest<?> request = manager.getRequestForToken(token);
                if (!isPlayerFallbackRequest(request, hutPos))
                {
                    if (request != null && request.getRequest() instanceof IDeliverable d)
                    {
                        probeDecision(token, "SKIP src=" + fallbackSource.get(token) + " state=" + request.getState()
                            + " item=" + probeDeliverable(d) + " reason=state/self-requester");
                    }
                    continue;
                }
                final IDeliverable deliverable = (IDeliverable) request.getRequest();
                if (!hasOnDemandOfferFor(deliverable))
                {
                    probeDecision(token, "SKIP src=" + fallbackSource.get(token) + " state=" + request.getState()
                        + " item=" + probeDeliverable(deliverable) + " directOffer=false");
                    continue;
                }
                final TopDeliverable top = findTopDeliverable(manager, request);
                final CaravanRequestPlan plan = buildPlanFor(token, top != null ? top.token() : token, deliverable, false);
                if (plan != null)
                {
                    probeDecision(token, "DIRECT_PLAN src=" + fallbackSource.get(token) + " state=" + request.getState()
                        + " item=" + probeDeliverable(deliverable) + " top=" + (top != null ? top.token() : token)
                        + " trades=" + plan.tradeIndices + " copies=" + plan.tradeCopies);
                    tryTakeOver(manager, request, plan);
                }
                else
                {
                    probeDecision(token, "SKIP src=" + fallbackSource.get(token) + " state=" + request.getState()
                        + " item=" + probeDeliverable(deliverable) + " directOffer=true plan=null (coverage/cap failure)");
                }
            }

            final Map<IToken<?>, List<IToken<?>>> blockedByTop = new LinkedHashMap<>();
            for (final IToken<?> token : fallbackTokens)
            {
                if (plans.containsKey(token))
                {
                    continue;
                }
                final IRequest<?> request = manager.getRequestForToken(token);
                if (!isPlayerFallbackRequest(request, hutPos))
                {
                    continue;
                }
                final IDeliverable deliverable = (IDeliverable) request.getRequest();
                if (hasOnDemandOfferFor(deliverable))
                {
                    // 可交易缺料优先；即使因报价次数不足未能建立计划，也不越过它去交易成品。
                    continue;
                }
                final TopDeliverable top = findTopDeliverable(manager, request);
                if (top == null || top.token().equals(token))
                {
                    probeDecision(token, "SKIP src=" + fallbackSource.get(token) + " state=" + request.getState()
                        + " item=" + probeDeliverable(deliverable) + " directOffer=false top=self/no-tradeable-ancestor");
                    continue;
                }
                blockedByTop.computeIfAbsent(top.token(), k -> new ArrayList<>()).add(token);
            }

            for (final IToken<?> topToken : blockedByTop.keySet())
            {
                if (plans.containsKey(topToken) || hasPlanUnderTop(topToken))
                {
                    for (final IToken<?> leaf : blockedByTop.get(topToken))
                    {
                        probeDecision(leaf, "WAIT top=" + topToken + " reason=existing-caravan-plan-under-top");
                    }
                    continue; // 同一链上先补充可交易材料。
                }
                final IRequest<?> topRequest = manager.getRequestForToken(topToken);
                if (topRequest == null || topRequest.getRequester() == null
                    || topRequest.getChildren().isEmpty()
                    || isHutRequester(topRequest, hutPos)
                    || !(topRequest.getRequest() instanceof IDeliverable topDeliverable))
                {
                    continue;
                }
                if (!hasOnDemandOfferFor(topDeliverable))
                {
                    for (final IToken<?> leaf : blockedByTop.get(topToken))
                    {
                        probeDecision(leaf, "SKIP top=" + topToken + " topItem=" + probeDeliverable(topDeliverable)
                            + " topOffer=false");
                    }
                    continue;
                }
                // 计算从顶层到这些不可交易叶子的路径；路径外仍有开放的原生分支时继续等待。
                final Set<IToken<?>> blockedPath = new HashSet<>(blockedByTop.get(topToken));
                for (final IToken<?> leafToken : blockedByTop.get(topToken))
                {
                    IRequest<?> cursor = manager.getRequestForToken(leafToken);
                    int depth = 0;
                    while (cursor != null && cursor.hasParent() && depth++ < MAX_ANCESTOR_DEPTH)
                    {
                        final IToken<?> parentToken = cursor.getParent();
                        if (topToken.equals(parentToken))
                        {
                            break;
                        }
                        blockedPath.add(parentToken);
                        cursor = manager.getRequestForToken(parentToken);
                    }
                }
                if (hasOpenSideBranch(manager, topToken, blockedPath))
                {
                    for (final IToken<?> leaf : blockedByTop.get(topToken))
                    {
                        probeDecision(leaf, "WAIT top=" + topToken + " topItem=" + probeDeliverable(topDeliverable)
                            + " reason=open-native-side-branch");
                    }
                    continue; // 仍有可等待的原生材料/制作分支，优先让其完成。
                }
                final CaravanRequestPlan plan = buildPlanFor(topToken, topToken, topDeliverable, true);
                if (plan == null)
                {
                    for (final IToken<?> leaf : blockedByTop.get(topToken))
                    {
                        probeDecision(leaf, "SKIP top=" + topToken + " topItem=" + probeDeliverable(topDeliverable)
                            + " topOffer=true topPlan=null (coverage/cap failure)");
                    }
                    continue;
                }
                for (final IToken<?> leaf : blockedByTop.get(topToken))
                {
                    probeDecision(leaf, "TOP_PLAN top=" + topToken + " topItem=" + probeDeliverable(topDeliverable)
                        + " trades=" + plan.tradeIndices + " copies=" + plan.tradeCopies);
                }
                plans.put(topToken, plan);
                try
                {
                    // 原生取消子请求：RequestHandler.onChildRequestCancelled 会清空顶层请求的全部
                    // 子链并调用 reassignRequest(topToken)。此时只有本 resolver 是候选，
                    // 因此同一次原生重分配就会把顶层请求交给商队。
                    final IToken<?> firstChild = topRequest.getChildren().iterator().next();
                    manager.updateRequestState(firstChild, RequestState.CANCELLED);
                }
                catch (final Exception ex)
                {
                    com.example.caravan.CaravanMod.LOGGER.warn(
                        "Caravan: 无法绕过不可交易的材料链 {}", String.valueOf(topToken), ex);
                }
                if (plans.get(topToken) == plan
                    && (plan.tradeTasks.isEmpty()
                        || !(manager.getResolverForRequest(topToken) instanceof CaravanTradeRequestResolver)))
                {
                    plans.remove(topToken);
                }
            }
        }
        catch (final Exception ex)
        {
            com.example.caravan.CaravanMod.LOGGER.warn("CaravanProbe: fallback scan EXCEPTION", ex);
        }
    }

    /**
     * 商队 resolver 的 attemptResolveRequest 在接手主请求时调用：
     * 为计划的每个交易分配创建真实原生的「商队交易订单」子请求。
     * 订单自身再创建成本 Stack 子请求；全部成本交付后才会启动商队行程。
     */
    public List<IToken<?>> createTradeTasksForPlan(
        final IRequestManager manager,
        final IRequest<?> mainRequest,
        final com.minecolonies.api.colony.requestsystem.requester.IRequester resolver)
    {
        final CaravanRequestPlan plan = plans.get(mainRequest.getId());
        if (plan == null)
        {
            return null;
        }
        if (!plan.tradeTasks.isEmpty())
        {
            final List<IToken<?>> stillOpen = new ArrayList<>();
            for (final IToken<?> token : plan.tradeTasks)
            {
                final IRequest<?> existing = manager.getRequestForToken(token);
                if (existing != null && !isFinishedState(existing.getState()))
                {
                    stillOpen.add(token);
                }
            }
            if (!stillOpen.isEmpty())
            {
                return stillOpen;
            }
            plan.tradeTasks.clear();
        }
        final List<IToken<?>> created = new ArrayList<>();
        for (int i = 0; i < plan.tradeIndices.size(); i++)
        {
            final TradeOfferData offer = getOffer(plan.tradeIndices.get(i));
            final int copies = i < plan.tradeCopies.size() ? plan.tradeCopies.get(i) : 0;
            if (offer == null || copies <= 0)
            {
                continue;
            }
            final CaravanTradeOrderRequestable order = new CaravanTradeOrderRequestable(
                offer.costs(), offer.result(), copies);
            final IToken<?> taskToken = manager.createRequest(resolver, order);
            plan.tradeTasks.add(taskToken);
            created.add(taskToken);
        }
        if (created.isEmpty())
        {
            plans.remove(mainRequest.getId());
            markDirty();
            com.example.caravan.CaravanMod.LOGGER.warn(
                "CaravanProbe: no trade task created for req={} (offers changed?)", mainRequest.getId());
            return null;
        }
        markDirty();
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: created trade task requests={} mainReq={} tasks={}",
            created, mainRequest.getId(), plan.tradeTasks);
        return created;
    }

    /**
     * 商队 resolver 的 resolveRequest 在交易订单被接手（或成本已满足后）调用：
     * 订单的 attemptResolveRequest 创建真实原生的成本 Stack 子请求（如 4 绿宝石）。
     * 原生仓库/工匠/快递员会完成这些成本请求，并自动挂上各自的 Delivery 子请求。
     */
    public List<IToken<?>> createTradeCostChildren(
        final IRequestManager manager,
        final IRequest<?> tradeRequest,
        final CaravanTradeOrderRequestable order,
        final com.minecolonies.api.colony.requestsystem.requester.IRequester resolver)
    {
        final List<IToken<?>> created = new ArrayList<>();
        try
        {
            for (final ItemStack perTrade : order.getCosts())
            {
                final int total = perTrade.getCount() * order.getTrades();
                if (total <= 0)
                {
                    continue;
                }
                final IToken<?> token = manager.createRequest(
                    resolver,
                    new com.minecolonies.api.colony.requestsystem.requestable.Stack(
                        perTrade.copyWithCount(1), total, total));
                created.add(token);
            }
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: created cost children orderReq={} order={} costs={}",
                tradeRequest.getId(), order, created);
        }
        catch (final Exception ex)
        {
            com.example.caravan.CaravanMod.LOGGER.warn(
                "CaravanProbe: create cost children FAILED orderReq={} order={}",
                tradeRequest.getId(), order, ex);
        }
        return created;
    }

    private CaravanRequestPlan findPlanForTask(final IToken<?> taskToken)
    {
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (plan.tradeTasks.contains(taskToken))
            {
                return plan;
            }
        }
        return null;
    }

    private boolean allTradeTasksReady(final IRequestManager manager, final CaravanRequestPlan plan)
    {
        if (plan.tradeTasks.isEmpty())
        {
            return false;
        }
        for (final IToken<?> taskToken : plan.tradeTasks)
        {
            final IRequest<?> task = manager.getRequestForToken(taskToken);
            if (task == null || !(task.getRequest() instanceof CaravanTradeOrderRequestable))
            {
                return false;
            }
            // 订单自身没有成本子请求且已被 resolver 异步持有：IN_PROGRESS 且没有 children。
            if (task.getState() != RequestState.IN_PROGRESS || task.hasChildren())
            {
                return false;
            }
        }
        return true;
    }

    /**
     * 商队 resolver.resolveRequest(交易订单) 被 MineColonies 在订单的成本子请求全部完成后调用。
     * 此时把计划标记为可执行；AI 将开始真正的商队行程。
     */
    public void onCaravanTradeCostsReady(final IRequestManager manager, final IRequest<?> tradeRequest)
    {
        final CaravanRequestPlan plan = findPlanForTask(tradeRequest.getId());
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: trade costs ready req={} planFound={}",
            tradeRequest.getId(), plan != null);
        if (plan == null || plan.delivering)
        {
            return;
        }
        if (!plan.active && allTradeTasksReady(manager, plan))
        {
            plan.active = true;
            plan.delivering = false;
            markDirty();
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: plan ACTIVE (all costs ready) mainReq={} item={} count={} tradeIndices={} tradeCopies={} tasks={}",
                plan.requestToken, plan.item.getItemStack(), plan.count, plan.tradeIndices, plan.tradeCopies, plan.tradeTasks);
            broadcastAccepted(manager, plan.requestToken);
        }
        else
        {
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: trade order ready but waiting other task costs req={} planActive={}",
                tradeRequest.getId(), plan.active);
        }
    }

    /**
     * 商队 resolver.resolveRequest(主请求) 被 MineColonies 在全部交易订单完成后调用。
     * 若成品已在商队小屋（delivering），则把主请求置 RESOLVED，进入原生成品 Delivery 链。
     */
    public void onCaravanMainReady(final IRequestManager manager, final IRequest<?> mainRequest)
    {
        final CaravanRequestPlan plan = plans.get(mainRequest.getId());
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: main resolve callback req={} state={} planFound={} active={} delivering={}",
            mainRequest.getId(), mainRequest.getState(), plan != null,
            plan != null && plan.active, plan != null && plan.delivering);
        if (plan == null || mainRequest.getState() != RequestState.IN_PROGRESS)
        {
            return;
        }
        if (plan.delivering)
        {
            manager.updateRequestState(mainRequest.getId(), RequestState.RESOLVED);
            return;
        }
        if (plan.active && allTradeTasksReady(manager, plan))
        {
            // 极端时序：所有交易订单已完成但成品尚未在 checkCaravanPlans 中标记；等待下一次 tick。
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: main ready but goods not marked ready yet req={}", mainRequest.getId());
        }
    }

    /**
     * 交易订单被重分配/取消时调用：若计划尚未进入成品交付，重新视为未就绪，
     * 等待订单重新创建成本链或由取消主链清理。
     */
    public void onCaravanTradeTaskUnassigned(final IRequestManager manager, final IRequest<?> tradeRequest)
    {
        final CaravanRequestPlan plan = findPlanForTask(tradeRequest.getId());
        if (plan != null && !plan.delivering && plan.active)
        {
            plan.active = false;
            markDirty();
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: trade task unassigned -> plan INACTIVE mainReq={} task={}",
                plan.requestToken, tradeRequest.getId());
        }
    }

    /**
     * 请求不再由商队 resolver 持有（被重分配/取消/完成）时删除计划。
     * 计划对应请求的 followup 完成回调不应调用本方法（Delivery 的 requester 是 resolver，
     * 其 token 不在 plans 中）。
     */
    public void removeCaravanPlan(final IToken<?> token)
    {
        if (plans.remove(token) != null)
        {
            markDirty();
            com.example.caravan.CaravanMod.LOGGER.info("CaravanProbe: plan REMOVED req={}", token);
        }
    }

    /**
     * 商队 resolver 的 native getFollowupRequestForCompletion：创建从商队小屋到请求原 requester
     * 的标准 Delivery 请求。由 RequestHandler.onRequestResolved 自动把它们挂成该请求的子请求，
     * 之后 Delivery 完成 → 父请求无 children → 原生自动 COMPLETED。
     */
    public List<IRequest<?>> createDeliveryFollowups(
        final IRequestManager manager,
        final IRequest<?> request,
        final com.minecolonies.api.colony.requestsystem.requester.IRequester resolver)
    {
        final CaravanRequestPlan plan = plans.get(request.getId());
        if (plan == null || !(request.getRequest() instanceof IDeliverable))
        {
            return null;
        }
        try
        {
            final ItemStack item = plan.item.getItemStack().copyWithCount(1);
            final int maxStack = Math.max(1, item.getMaxStackSize());
            final List<IRequest<?>> deliveries = new ArrayList<>();
            int remaining = plan.count;
            while (remaining > 0)
            {
                final int count = Math.min(remaining, maxStack);
                final Delivery delivery = new Delivery(
                    resolver.getLocation(),
                    request.getRequester().getLocation(),
                    item.copyWithCount(count),
                    AbstractDeliverymanRequestable.getDefaultDeliveryPriority(true));
                final IToken<?> deliveryToken = manager.createRequest(resolver, delivery);
                final IRequest<?> deliveryRequest = manager.getRequestForToken(deliveryToken);
                if (deliveryRequest != null)
                {
                    deliveries.add(deliveryRequest);
                }
                remaining -= count;
            }
            plan.delivering = true;
            markDirty();
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: followup Delivery requests={} target={} stack={} x{} totalCreated={}",
                request.getId(), request.getRequester().getLocation().getInDimensionLocation(),
                item.getItem(), plan.count, deliveries.size());
            return deliveries.isEmpty() ? null : deliveries;
        }
        catch (final Exception ex)
        {
            com.example.caravan.CaravanMod.LOGGER.warn(
                "CaravanProbe: create followup Delivery FAILED req={}", String.valueOf(request.getId()), ex);
            return null;
        }
    }

    /**
     * 检查商队计划：清理已结束/被重分配的请求；对已到货的计划调用管理器置 RESOLVED，
     * 由 resolver 的原生 followup 机制挂载 Delivery 并推进 COMPLETED。
     * 不再手动拆父链、改状态或取消任何非商队请求。
     */
    private void checkCaravanPlans(final IRequestManager manager)
    {
        for (final Map.Entry<IToken<?>, CaravanRequestPlan> entry : new ArrayList<>(plans.entrySet()))
        {
            final IToken<?> token = entry.getKey();
            final CaravanRequestPlan plan = entry.getValue();
            final IRequest<?> request = manager.getRequestForToken(token);
            if (request == null)
            {
                com.example.caravan.CaravanMod.LOGGER.info("CaravanProbe: plan cleanup req={} request=null active={} delivering={}",
                    token, plan.active, plan.delivering);
                plans.remove(token);
                continue;
            }
            final RequestState state = request.getState();
            if (state == RequestState.COMPLETED)
            {
                com.example.caravan.CaravanMod.LOGGER.info(
                    "CaravanProbe: plan COMPLETED req={} item={} active={}", token, plan.item.getItemStack(), plan.active);
                if (plan.active)
                {
                    broadcastCompleted(manager, token);
                }
                plans.remove(token);
                markDirty();
                continue;
            }
            if (state == RequestState.CANCELLED || state == RequestState.FAILED
                || state == RequestState.OVERRULED || state == RequestState.RECEIVED)
            {
                com.example.caravan.CaravanMod.LOGGER.info(
                    "CaravanProbe: plan cleanup req={} state={} active={} delivering={}", token, state, plan.active, plan.delivering);
                plans.remove(token);
                markDirty();
                continue;
            }
            if (!plan.active)
            {
                continue;
            }
            if (state == RequestState.RESOLVED || state == RequestState.FOLLOWUP_IN_PROGRESS)
            {
                plan.delivering = true;
                continue;
            }
            if (state != RequestState.IN_PROGRESS)
            {
                com.example.caravan.CaravanMod.LOGGER.info(
                    "CaravanProbe: plan cleanup req={} unexpectedState={} active={}", token, state, plan.active);
                plans.remove(token);
                markDirty();
                continue;
            }
            try
            {
                if (!(manager.getResolverForRequest(token) instanceof CaravanTradeRequestResolver))
                {
                    com.example.caravan.CaravanMod.LOGGER.info(
                        "CaravanProbe: plan cleanup req={} no-longer-owned-by-caravan resolver={}",
                        token, manager.getResolverForRequest(token));
                    plans.remove(token);
                    markDirty();
                }
            }
            catch (final Exception ignored)
            {
                plans.remove(token);
                markDirty();
            }
        }

        // 保留已进入 Delivery 阶段的计划成果，防止同一批小屋库存被第二个计划重复认领。
        final Map<ItemStorage, Integer> reserved = new HashMap<>();
        for (final CaravanRequestPlan plan : plans.values())
        {
            if (plan.active && plan.delivering)
            {
                reserved.merge(plan.item, plan.count, Integer::sum);
            }
        }
        for (final CaravanRequestPlan plan : new ArrayList<>(plans.values()))
        {
            if (plan.delivering)
            {
                continue;
            }
            final IRequest<?> request = manager.getRequestForToken(plan.requestToken);
            if (request == null || request.getState() != RequestState.IN_PROGRESS)
            {
                continue;
            }
            if (!plan.active)
            {
                // 重载后或者交易订单刚完成成本链时，可能没有新的 resolver 回调；这里补一次就绪判定。
                if (!plan.tradeTasks.isEmpty() && allTradeTasksReady(manager, plan))
                {
                    plan.active = true;
                    markDirty();
                    com.example.caravan.CaravanMod.LOGGER.info(
                        "CaravanProbe: plan ACTIVE (checked ready) mainReq={} item={} count={} trades={} copies={} tasks={}",
                        plan.requestToken, plan.item.getItemStack(), plan.count,
                        plan.tradeIndices, plan.tradeCopies, plan.tradeTasks);
                    broadcastAccepted(manager, plan.requestToken);
                }
                else
                {
                    continue;
                }
            }
            final int have = countInHut(plan.item.getItemStack());
            final int alreadyReserved = reserved.getOrDefault(plan.item, 0);
            if (have - alreadyReserved < plan.count)
            {
                continue;
            }
            reserved.merge(plan.item, plan.count, Integer::sum);
            plan.delivering = true;
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: goods ready req={} item={} need={} hutHave={} reserved={} tasks={} -> resolve trade tasks",
                plan.requestToken, plan.item.getItemStack(), plan.count, have, alreadyReserved, plan.tradeTasks);
            try
            {
                boolean resolvedTask = false;
                for (final IToken<?> taskToken : plan.tradeTasks)
                {
                    final IRequest<?> task = manager.getRequestForToken(taskToken);
                    if (task != null && task.getState() == RequestState.IN_PROGRESS)
                    {
                        manager.updateRequestState(taskToken, RequestState.RESOLVED);
                        resolvedTask = true;
                    }
                }
                if (!resolvedTask)
                {
                    // 兼容没有交易订单的历史计划：直接把主请求交给原生 followup。
                    final IRequest<?> main = manager.getRequestForToken(plan.requestToken);
                    if (main != null && main.getState() == RequestState.IN_PROGRESS && !main.hasChildren())
                    {
                        manager.updateRequestState(plan.requestToken, RequestState.RESOLVED);
                    }
                }
                markDirty();
            }
            catch (final Exception ex)
            {
                plan.delivering = false;
                com.example.caravan.CaravanMod.LOGGER.warn(
                    "CaravanProbe: goods ready but resolve trade task FAILED req={}", String.valueOf(plan.requestToken), ex);
            }
        }
    }

    /**
     * 旧版本留下的自有 M（CaravanTradeRequestable）不再属于新流程。
     * 用原生取消让它们连同子请求一起清理，父请求会由 RequestHandler.onChildRequestCancelled
     * 正常重置/重分配，从而解除旧存档里被旧 M 卡住的研究/工匠请求。
     * 新流程不会再创建这种请求，因此正常情况下此扫描很快结束。
     */
    private void cancelLegacyCaravanRequests(final IRequestManager manager)
    {
        if (!(manager instanceof IStandardRequestManager standard))
        {
            return;
        }
        int cancelled = 0;
        for (final IRequest<?> snapshot : new ArrayList<>(standard.getRequestIdentitiesDataStore().getIdentities().values()))
        {
            final IRequest<?> current = manager.getRequestForToken(snapshot.getId());
            if (current == null || !(current.getRequest() instanceof CaravanTradeRequestable))
            {
                continue;
            }
            final RequestState state = current.getState();
            if (state == RequestState.COMPLETED || state == RequestState.CANCELLED || state == RequestState.FAILED
                || state == RequestState.OVERRULED || state == RequestState.RECEIVED)
            {
                continue;
            }
            try
            {
                // 原生取消：M 有父请求时触发父请求清空子链并重分配；无父时递归取消其 S 子链。
                manager.updateRequestState(current.getId(), RequestState.CANCELLED);
                cancelled++;
            }
            catch (final Exception ex)
            {
                com.example.caravan.CaravanMod.LOGGER.warn(
                    "Caravan: 清理旧版本商队标记请求 {} 失败", String.valueOf(current.getId()), ex);
            }
        }
        if (cancelled > 0)
        {
            com.example.caravan.CaravanMod.LOGGER.info("Caravan: 已清理 {} 个旧版本商队标记请求", cancelled);
        }
    }

    /**
     * 将村民的全部交易写入小屋（同一村民覆盖旧记录）。
     * 修复：设置按“村民UUID+条目序号”保存，重录后旧交易的模式/数量
     * 按条目位置保留（新增交易默认禁用），【重复】不会被重置为【禁用】。
     */
    public void addVillagerTrades(final Villager villager, final ServerLevel level)
    {
        // 若该村民还带着未结算的模拟经验（此前未加载时累计），先一并授予实体。
        for (final VillagerTradeEntry old : villagers)
        {
            if (old.villagerId().equals(villager.getUUID()) && old.pendingXp() > 0)
            {
                applyXpToLoadedVillager(villager, old.pendingXp());
                break;
            }
        }
        final VillagerTradeEntry entry = VillagerTradeEntry.fromVillager(villager, level);
        if (entry.offers().isEmpty())
        {
            return;
        }
        // 修复：直接以村民实体的当前状态重录——xpEarned = 村民当前总经验，
        // pendingXp = 0，GUI 经验显示不再归零。
        villagers.removeIf(v -> v.villagerId().equals(entry.villagerId()));
        villagers.add(entry);
        sortVillagersByDistance();
        markDirty();
    }

    private void sortVillagersByDistance()
    {
        final BlockPos hut = getBuilding() != null ? getBuilding().getPosition() : null;
        if (hut == null)
        {
            return;
        }
        villagers.sort(Comparator.comparingDouble(v -> v.workstationPos().distSqr(hut)));
    }

    /** 为某位村民累计模拟经验（村民实体未加载时计入；加载后统一补升级）。 */
    public void addXpToVillager(final UUID villagerId, final int xp)
    {
        for (int i = 0; i < villagers.size(); i++)
        {
            final VillagerTradeEntry entry = villagers.get(i);
            if (entry.villagerId().equals(villagerId))
            {
                villagers.set(i, new VillagerTradeEntry(
                    entry.villagerId(), entry.profession(), entry.level(),
                    entry.workstationPos(), entry.offers(), entry.xpEarned(),
                    entry.pendingXp() + xp, entry.waystoneUid(), entry.waystoneName()));
                markDirty();
                return;
            }
        }
    }

    /**
     * 殖民地每 tick：若已记录村民带着模拟经验且实体已加载，则补升级、
     * 生成新等级交易并重新记录，使小屋 GUI 显示其最新交易。
     */
    @Override
    public void onColonyTick(final IColony colony)
    {
        final Level level = colony.getWorld();
        if (!(level instanceof ServerLevel serverLevel))
        {
            return;
        }
        // 存档中已有商队小屋需主动补注册 resolver，否则新兜底请求无人接手。
        ensureResolverRegistered(colony);
        final IRequestManager manager = colony.getRequestManager();
        if (manager != null)
        {
            cancelLegacyCaravanRequests(manager);
            checkCaravanPlans(manager);
            scanFallbackResolverRequests(manager);
            // 新接手的计划若小屋已有足够成品，可立即进入原生 Delivery 阶段。
            checkCaravanPlans(manager);
        }
        ensureRepeatTradePlans();
        // 商队成员距离领袖超过 100 格时，将其传送到领袖旁边。
        teleportStrayMembers(serverLevel);
        // 避免在打开 GUI 时一次性扫描所有村民造成卡顿。
        if (waystoneBatchIndex >= 0)
        {
            if (++waystoneBatchTicks >= 20)
            {
                waystoneBatchTicks = 0;
                processWaystoneBatch(serverLevel);
            }
        }
        // 每 200 刻（约 10 秒）为所有记录重新计算 100 格内的 Waystone 名称。
        if (++waystoneRefreshTicks >= 200)
        {
            waystoneRefreshTicks = 0;
            refreshWaystoneNames(serverLevel);
        }
        for (final VillagerTradeEntry entry : new ArrayList<>(villagers))
        {
            final Entity entity = serverLevel.getEntity(entry.villagerId());
            if (!(entity instanceof Villager villager))
            {
                continue;
            }
            // 实体的经验/等级/交易列表与记录不一致——以实体当前状态重录，
            // 新解锁的交易与升级后的经验/交易同步到商队小屋 GUI。
            if (entry.pendingXp() > 0)
            {
                applyXpToLoadedVillager(villager, entry.pendingXp());
            }
            if (entry.pendingXp() > 0
                || entry.xpEarned() != villager.getVillagerXp()
                || entry.level() != villager.getVillagerData().getLevel()
                || entry.offers().size() != villager.getOffers().size())
            {
                villagers.remove(entry);
                villagers.add(VillagerTradeEntry.fromVillager(villager, serverLevel));
                sortVillagersByDistance();
                markDirty();
            }
        }
    }

    private void ensureResolverRegistered(final IColony colony)
    {
        if (resolverRegistered)
        {
            return;
        }
        try
        {
            final IRequestManager manager = colony.getRequestManager();
            if (manager instanceof IStandardRequestManager standard)
            {
                final IProviderHandler handler = standard.getProviderHandler();
                if (handler.getRegisteredResolvers(getBuilding()).isEmpty())
                {
                    manager.onProviderAddedToColony(getBuilding());
                }
                resolverRegistered = true;
            }
        }
        catch (final Exception ignored)
        {
            // 请求系统未就绪时下个殖民地刻重试。
        }
    }

    /**
     * 此检测每殖民地刻执行一次（minecolonies 殖民地刻 = 20 游戏刻 = 1 秒）。
     */
    private void teleportStrayMembers(final ServerLevel level)
    {
        try
        {
            AbstractEntityCitizen leader = null;
            final List<AbstractEntityCitizen> members = new ArrayList<>();
            for (final WorkerBuildingModule workerModule : getBuilding().getModulesByType(WorkerBuildingModule.class))
            {
                for (final ICitizenData citizen : workerModule.getAssignedCitizen())
                {
                    final var entity = citizen.getEntity().orElse(null);
                    if (entity == null)
                    {
                        continue;
                    }
                    if (citizen.getJob() instanceof JobCaravanLeader)
                    {
                        leader = entity;
                    }
                    else if (citizen.getJob() instanceof JobCaravanMember)
                    {
                        members.add(entity);
                    }
                }
            }
            if (leader == null || members.isEmpty())
            {
                return;
            }
            final BlockPos leaderPos = leader.blockPosition();
            for (final AbstractEntityCitizen member : members)
            {
                if (member.blockPosition().distSqr(leaderPos) > MEMBER_TELEPORT_DISTANCE_SQ)
                {
                    member.teleportTo(
                        leaderPos.getX() + 0.5 + level.random.nextInt(3) - 1,
                        leaderPos.getY(),
                        leaderPos.getZ() + 0.5 + level.random.nextInt(3) - 1);
                    member.getNavigation().stop();
                }
            }
        }
        catch (final Exception ignored)
        {
            // 殖民地/建筑数据未就绪时静默跳过。
        }
    }

    public void startWaystoneRefresh()
    {
        waystoneBatchIndex = 0;
        waystoneBatchTicks = 0;
    }

    private void processWaystoneBatch(final ServerLevel level)
    {
        boolean changed = false;
        int processed = 0;
        while (waystoneBatchIndex >= 0 && waystoneBatchIndex < villagers.size() && processed < WAYSTONE_BATCH_SIZE)
        {
            final int index = waystoneBatchIndex++;
            final VillagerTradeEntry entry = villagers.get(index);
            final WaystoneHelper.WaystoneInfo info =
                VillagerTradeEntry.refreshWaystoneInfo(level, entry.workstationPos());
            final UUID newUid = info != null ? info.waystoneUid() : null;
            final String newName = info != null ? info.waystoneName() : null;
            if (!Objects.equals(newUid, entry.waystoneUid()) || !Objects.equals(newName, entry.waystoneName()))
            {
                villagers.set(index, new VillagerTradeEntry(
                    entry.villagerId(), entry.profession(), entry.level(),
                    entry.workstationPos(), entry.offers(), entry.xpEarned(),
                    entry.pendingXp(), newUid, newName));
                changed = true;
            }
            processed++;
        }
        if (waystoneBatchIndex >= villagers.size())
        {
            waystoneBatchIndex = -1;
        }
        if (changed)
        {
            markDirty();
        }
    }

    private void refreshWaystoneNames(final ServerLevel level)
    {
        boolean changed = false;
        for (int i = 0; i < villagers.size(); i++)
        {
            final VillagerTradeEntry entry = villagers.get(i);
            final WaystoneHelper.WaystoneInfo info =
                VillagerTradeEntry.refreshWaystoneInfo(level, entry.workstationPos());
            final UUID newUid = info != null ? info.waystoneUid() : null;
            final String newName = info != null ? info.waystoneName() : null;
            if (!Objects.equals(newUid, entry.waystoneUid()) || !Objects.equals(newName, entry.waystoneName()))
            {
                villagers.set(i, new VillagerTradeEntry(
                    entry.villagerId(), entry.profession(), entry.level(),
                    entry.workstationPos(), entry.offers(), entry.xpEarned(),
                    entry.pendingXp(), newUid, newName));
                changed = true;
            }
        }
        if (changed)
        {
            markDirty();
        }
    }

    /** 把经验应用到已加载的村民：写经验、按阈值升级、按原版交易池补充新交易。 */
    public static void applyXpToLoadedVillager(final Villager villager, final int xp)
    {
        // 修复：1.21.1 中 AbstractVillager.overrideXp 是空实现（no-op），
        // 必须用 setVillagerXp 才能真正写入经验值。
        villager.setVillagerXp(villager.getVillagerXp() + xp);
        final VillagerData data = villager.getVillagerData();
        final int baseLevel = data.getLevel();
        int level = baseLevel;
        int remaining = villager.getVillagerXp();
        while (VillagerData.canLevelUp(level) && remaining >= VillagerData.getMaxXpPerLevel(level))
        {
            remaining -= VillagerData.getMaxXpPerLevel(level);
            level++;
        }
        if (level > baseLevel)
        {
            villager.setVillagerData(new VillagerData(data.getType(), data.getProfession(), level));
            for (int l = baseLevel + 1; l <= level; l++)
            {
                final ItemListing[] listings = tradePoolFor(villager, l);
                if (listings != null)
                {
                    addOffersFromListings(villager, villager.getOffers(), listings, 2);
                }
            }
        }
    }

    /** 获取某职业指定等级的原版交易池（兼容 trade_rebalance 数据包）。 */
    public static ItemListing[] tradePoolFor(final Villager villager, final int level)
    {
        final boolean experimental = villager.level().enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE);
        final Map<VillagerProfession, Int2ObjectMap<ItemListing[]>> trades =
            experimental ? VillagerTrades.EXPERIMENTAL_TRADES : VillagerTrades.TRADES;
        final Int2ObjectMap<ItemListing[]> pool = trades.get(villager.getVillagerData().getProfession());
        return pool != null ? pool.get(level) : null;
    }

    /** 复刻原版 addOffersFromItemListings：随机抽取至多 count 个交易加入列表。 */
    public static void addOffersFromListings(
        final Villager villager,
        final MerchantOffers offers,
        final ItemListing[] listings,
        final int count)
    {
        final List<ItemListing> pool = new ArrayList<>(List.of(listings));
        Collections.shuffle(pool);
        final int amount = Math.min(count, pool.size());
        for (int i = 0; i < amount; i++)
        {
            final MerchantOffer offer = pool.remove(0).getOffer(villager, villager.getRandom());
            if (offer != null)
            {
                offers.add(offer);
            }
        }
    }

    @Override
    public void serializeNBT(final HolderLookup.Provider provider, final CompoundTag tag)
    {
        final ListTag villagerList = new ListTag();
        for (final VillagerTradeEntry entry : villagers)
        {
            villagerList.add(entry.save(provider));
        }
        tag.put(TAG_VILLAGERS, villagerList);

        tag.put(TAG_MODES, writeSettingList(modes, TradeMode::ordinal));
        tag.put(TAG_QUANTITIES, writeSettingList(quantities, value -> value));

        final ListTag nameList = new ListTag();
        for (final Map.Entry<UUID, String> entry : customNames.entrySet())
        {
            final CompoundTag nameTag = new CompoundTag();
            nameTag.putUUID("u", entry.getKey());
            nameTag.putString("n", entry.getValue());
            nameList.add(nameTag);
        }
        tag.put(TAG_CUSTOM_NAMES, nameList);

        final ListTag orderList = new ListTag();
        for (final int idx : offerOrder)
        {
            final CompoundTag orderTag = new CompoundTag();
            orderTag.putInt("i", idx);
            orderList.add(orderTag);
        }
        tag.put(TAG_OFFER_ORDER, orderList);

        // 持久化商队兜底计划：请求 token、顶层 token、物品/需求数量、交易分配。
        // 重载后 resolver 仍由原生请求系统持有；该列表让模块能继续等待/创建 Delivery。
        final ListTag planList = new ListTag();
        try
        {
            final IFactoryController controller = getBuilding().getColony()
                .getRequestManager().getFactoryController();
            for (final CaravanRequestPlan plan : plans.values())
            {
                // pending（尚未被 resolver 接手）不持久化；一旦主请求已接手，即使成本还没齐也要保存交易订单 token。
                if (plan.tradeTasks.isEmpty() && !plan.active)
                {
                    continue;
                }
                final CompoundTag planTag = new CompoundTag();
                planTag.put("request", controller.serializeTag(provider, plan.requestToken));
                planTag.put("top", controller.serializeTag(provider, plan.topToken));
                planTag.put("item", plan.item.getItemStack().saveOptional(provider));
                planTag.putInt("count", plan.count);
                planTag.putIntArray("tradeIndices", plan.tradeIndices.stream().mapToInt(Integer::intValue).toArray());
                planTag.putIntArray("tradeCopies", plan.tradeCopies.stream().mapToInt(Integer::intValue).toArray());
                planTag.putBoolean("bypassed", plan.bypassedCrafting);
                planTag.putBoolean("delivering", plan.delivering);
                final ListTag taskList = new ListTag();
                for (final IToken<?> taskToken : plan.tradeTasks)
                {
                    taskList.add(controller.serializeTag(provider, taskToken));
                }
                planTag.put("tradeTasks", taskList);
                planList.add(planTag);
            }
        }
        catch (final Exception ignored)
        {
            // 请求系统未就绪时跳过（重载后重新扫描玩家解析方）。
        }
        tag.put(TAG_PLANS, planList);
    }

    private static <V> ListTag writeSettingList(final Map<String, V> settings, final java.util.function.ToIntFunction<V> valueOf)
    {
        final ListTag list = new ListTag();
        for (final Map.Entry<String, V> entry : settings.entrySet())
        {
            final String[] parts = entry.getKey().split(":", 2);
            if (parts.length != 2)
            {
                continue;
            }
            final CompoundTag tag = new CompoundTag();
            tag.putString("u", parts[0]);
            tag.putInt("i", Integer.parseInt(parts[1]));
            tag.putInt("v", valueOf.applyAsInt(entry.getValue()));
            list.add(tag);
        }
        return list;
    }

    @Override
    public void deserializeNBT(final HolderLookup.Provider provider, final CompoundTag tag)
    {
        villagers.clear();
        for (final Tag element : tag.getList(TAG_VILLAGERS, Tag.TAG_COMPOUND))
        {
            villagers.add(VillagerTradeEntry.load(provider, (CompoundTag) element));
        }
        sortVillagersByDistance();
        modes.clear();
        readSettingList(tag.getList(TAG_MODES, Tag.TAG_COMPOUND), modes,
            ordinal -> ordinal >= 0 && ordinal < TradeMode.values().length ? TradeMode.values()[ordinal] : TradeMode.DISABLED);
        quantities.clear();
        readSettingList(tag.getList(TAG_QUANTITIES, Tag.TAG_COMPOUND), quantities, value -> value);

        customNames.clear();
        for (final Tag element : tag.getList(TAG_CUSTOM_NAMES, Tag.TAG_COMPOUND))
        {
            final CompoundTag nameTag = (CompoundTag) element;
            customNames.put(nameTag.getUUID("u"), nameTag.getString("n"));
        }
        offerOrder.clear();
        for (final Tag element : tag.getList(TAG_OFFER_ORDER, Tag.TAG_COMPOUND))
        {
            offerOrder.add(((CompoundTag) element).getInt("i"));
        }
        plans.clear();
        for (final Tag element : tag.getList(TAG_PLANS, Tag.TAG_COMPOUND))
        {
            try
            {
                final IFactoryController controller = getBuilding().getColony()
                    .getRequestManager().getFactoryController();
                final CompoundTag planTag = (CompoundTag) element;
                final IToken<?> requestToken = (IToken<?>) controller.deserializeTag(
                    provider, planTag.getCompound("request"));
                final IToken<?> topToken = (IToken<?>) controller.deserializeTag(
                    provider, planTag.getCompound("top"));
                final ItemStack item = ItemStack.parseOptional(provider, planTag.getCompound("item"));
                final int count = planTag.getInt("count");
                final int[] indexArray = planTag.getIntArray("tradeIndices");
                final int[] copyArray = planTag.getIntArray("tradeCopies");
                if (requestToken == null || item.isEmpty() || count <= 0 || indexArray.length != copyArray.length)
                {
                    continue;
                }
                final List<Integer> indices = new ArrayList<>();
                final List<Integer> copies = new ArrayList<>();
                for (int i = 0; i < indexArray.length; i++)
                {
                    indices.add(indexArray[i]);
                    copies.add(copyArray[i]);
                }
                final List<IToken<?>> tasks = new ArrayList<>();
                for (final Tag taskTag : planTag.getList("tradeTasks", Tag.TAG_COMPOUND))
                {
                    final IToken<?> taskToken = (IToken<?>) controller.deserializeTag(provider, (CompoundTag) taskTag);
                    if (taskToken != null)
                    {
                        tasks.add(taskToken);
                    }
                }
                plans.put(requestToken, new CaravanRequestPlan(
                    requestToken, topToken != null ? topToken : requestToken,
                    new ItemStorage(item.copyWithCount(1)), count, indices, copies, tasks,
                    planTag.getBoolean("bypassed"), true, planTag.getBoolean("delivering")));
            }
            catch (final Exception ignored)
            {
                // 令牌/工厂未就绪或旧存档数据时跳过；下个 tick 的原生扫描会重新评估玩家请求。
            }
        }
    }

    private static <V> void readSettingList(
        final ListTag list,
        final Map<String, V> settings,
        final java.util.function.IntFunction<V> valueOf)
    {
        for (final Tag element : list)
        {
            final CompoundTag tag = (CompoundTag) element;
            settings.put(tag.getString("u") + ":" + tag.getInt("i"), valueOf.apply(tag.getInt("v")));
        }
    }

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buffer)
    {
        // 确保 GUI 打开/刷新时拿到的始终是最新结果（石碑命名、摧毁、新增即时生效，
        // 不再依赖存储的旧名称）。
        final Level world = getBuilding() != null ? getBuilding().getColony().getWorld() : null;
        if (world instanceof ServerLevel serverLevel)
        {
            refreshWaystoneNames(serverLevel);
        }

        buffer.writeVarInt(villagers.size());
        for (final VillagerTradeEntry entry : villagers)
        {
            entry.toBuffer(buffer);
        }

        // 设置：村民UUID + 条目序号 + 模式 + 数量
        buffer.writeVarInt(modes.size());
        for (final Map.Entry<String, TradeMode> entry : modes.entrySet())
        {
            writeSettingToBuffer(buffer, entry.getKey(), entry.getValue().ordinal());
        }
        buffer.writeVarInt(quantities.size());
        for (final Map.Entry<String, Integer> entry : quantities.entrySet())
        {
            writeSettingToBuffer(buffer, entry.getKey(), entry.getValue());
        }
        // 与数量一并同步给客户端，客户端显示时优先采用待应用值——
        // 否则点击按钮后 0.5 秒内服务器同步会把旧值推回客户端，界面跳回原状态。
        buffer.writeVarInt(pendingModes.size());
        for (final Map.Entry<String, TradeMode> entry : pendingModes.entrySet())
        {
            writeSettingToBuffer(buffer, entry.getKey(), entry.getValue().ordinal());
        }
        buffer.writeVarInt(pendingQuantities.size());
        for (final Map.Entry<String, Integer> entry : pendingQuantities.entrySet())
        {
            writeSettingToBuffer(buffer, entry.getKey(), entry.getValue());
        }
        buffer.writeVarInt(customNames.size());
        for (final Map.Entry<UUID, String> entry : customNames.entrySet())
        {
            buffer.writeUUID(entry.getKey());
            buffer.writeUtf(entry.getValue());
        }
        buffer.writeVarInt(offerOrder.size());
        for (final int idx : offerOrder)
        {
            buffer.writeVarInt(idx);
        }
        buffer.writeVarInt(getMaxSelection());
    }

    private static void writeSettingToBuffer(final RegistryFriendlyByteBuf buffer, final String key, final int value)
    {
        final String[] parts = key.split(":", 2);
        buffer.writeUtf(parts[0]);
        buffer.writeVarInt(Integer.parseInt(parts[1]));
        buffer.writeVarInt(value);
    }
}

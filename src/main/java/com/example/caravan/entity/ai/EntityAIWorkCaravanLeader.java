package com.example.caravan.entity.ai;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.CaravanGuardHelper;
import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.example.caravan.colony.buildings.modules.TradeOfferData;
import com.example.caravan.colony.buildings.modules.VillagerTradeEntry;
import com.example.caravan.colony.jobs.JobCaravanMember;
import com.example.caravan.colony.jobs.JobCaravanLeader;
import com.example.caravan.colony.jobs.JobCaravanLeader.TripStatus;
import com.example.caravan.colony.jobs.JobCaravanLeader.TripTrade;
import com.example.caravan.colony.jobs.JobCaravanLeader.CaravanStatus;
import com.example.caravan.entity.CaravanExperienceHandler;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.crafting.ItemStorage;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.research.util.ResearchConstants;
import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.AIWorkerState;
import com.minecolonies.api.entity.ai.statemachine.states.IAIState;
import com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.IBooleanConditionSupplier;
import com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.IStateSupplier;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.inventory.InventoryCitizen;
import com.minecolonies.api.util.InventoryUtils;
import com.minecolonies.api.util.ItemStackUtils;
import com.minecolonies.api.util.StatsUtil;
import com.minecolonies.api.util.constant.CitizenConstants;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.util.AttributeModifierUtils;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 商队领袖 AI。
 *
 * <p>状态流：</p>
 * <pre>
 *   IDLE --存在可用订单--> START_WORKING --decide--> PREPARE(备货+400刻等待)
 *     -> DEPART(就近选择目标) -> [目标在殖民地内] TRADE(工作方块旁停留80刻完成交易)
 *                            -> [目标在殖民地外] 走到边界 -> AWAY(去程/回程模拟)
 *     -> RETURN(回小屋入库) -> IDLE
 * </pre>
 *
 * <p>核心规则：</p>
 * <ul>
 *   <li>一次出行尝试交易列表中所有可用（非禁用）交易，按“最近目标优先”逐一执行；</li>
 *   <li>【单次】交易完成后自动转为禁用；【重复】交易每次出行前重新请求物品；</li>
 *   <li>目标在殖民地边界内：在工作方块附近停留 80 游戏刻后完成交易，不进入消失状态；</li>
 *   <li>目标在边界外：走到离目标最近的边界点后消失，进入“去程/回程”模拟：
 *       记录当前位置到最远剩余目标的距离（格），每 20 游戏刻减 10 格；
 *       去程归零转为回程并重置距离，回程再归零时归来；</li>
 *   <li>背包满或订单完成时返回小屋入库。</li>
 *   <li>备货采用“尽力而为”模式（参考卫兵：会请求护甲，但没有护甲不影响工作）：
 *       请求按精确缺额创建，长期未送达时（硬上限 1200 刻）清空请求并带着现有
 *       物品出发，能完成的交易完成、不能的标记失败，绝不无限期等待。</li>
 *   <li>每个游戏日白天开始时再做一次“尽力而为”检查：只要满足任意一个交易的
 *       最低要求，直接出发交易。</li>
 * </ul>
 */
public class EntityAIWorkCaravanLeader extends AbstractEntityAIBasic<JobCaravanLeader, BuildingCaravanLeader>
{
    /** 殖民地半径（格）：离开该范围视为“外出”。 */
    private static final int COLONY_EXIT_RANGE = 100;
    private static final int STORAGE_RANGE_SQUARED = 36;
    private static final int WANDER_RADIUS = 5;
    /** 备货完成后的等待时间（游戏刻）。 */
    private static final int PREPARE_WAIT_TICKS = 400;
    /** 在目标工作方块附近的停留时间（游戏刻），之后完成交易。 */
    private static final int TRADE_WAIT_TICKS = 80;
    /** 自定义状态处理器的 tick 间隔（即“每 20 游戏刻减 10 格”的节拍）。 */
    private static final int STATE_TICK = 20;
    /**
     * 商队领袖自定义状态。
     */
    private enum CaravanState implements IAIState
    {
        /** 备货：请求物品，任一交易满足后等待 400 刻出发。 */
        PREPARE,
        /** 赶路：就近选择目标；边界外目标先走到边界点。 */
        DEPART,
        /** 交易：在目标工作方块旁停留 80 刻后完成该笔交易。 */
        TRADE,
        /** 每日白天开始时回小屋方块（若不在附近）。 */
        GOTO_HUT,
        /** 消失：去程/回程距离模拟。 */
        AWAY,
        /** 回归：回小屋并入库，必要时继续剩余订单。 */
        RETURN,
        WANDER;

        @Override
        public boolean isOkayToEat()
        {
            // 消失期间不允许进食（隐形状态）。
            return this != AWAY;
        }
    }

    /** 备货等待计时器（400 刻）。 */
    private int prepareWait;
    /** 交易停留计时器（80 刻）。 */
    private int tradeWait;
    /** “物品栏已满足至少一项交易”的检测计时器（每 80 刻检测一次）。 */
    private int detectTicks;
    /** 备货总计时（硬上限）：请求系统长期未送达时，强制出发（参考卫兵：请求护甲但不影响工作）。 */
    private int totalPrepareTicks;
    /** 本轮备货是否已提示过“补给不足无法出发”（每轮行程最多提示一次）。 */
    private boolean supplyWarningSent;
    /** 上次执行“每日尽力而为检查”的游戏日。 */
    private long lastDailyCheckDay = -1;
    /** 已创建的请求令牌（按物品去重，防止同一物品被反复请求）。 */
    private final Map<Item, IToken<?>> trackedRequests = new HashMap<>();
    /**
     *  避免市民因待处理的公民请求进入 minecolonies 的 NEEDS_ITEM（“正在等待所需物品”）
     *  状态后本 AI 停止执行、无法再提取/请求帐篷。 */
    private IToken<?> tentRequestToken;
    /** 备货硬上限（游戏刻）：超过后不再等待请求，带着现有物品出发。 */
    private static final int MAX_PREPARE_TICKS = 1200;
    /** 当前正在执行的目标订单（用于 TRADE 状态）。 */
    private TripTrade currentTrade;
    /** 上次应用速度加成的敏捷等级（变化时才刷新，避免每 tick 重复加修饰符）。 */
    private int lastAgilityLevel = -1;
    private int wanderTimer;
    private BlockPos wanderTarget;
    private int colonyWalkTicks;
    /**
     *  出口点不可达/寻路卡住时强制继续模拟，避免距离永久冻结。 */
    private static final int COLONY_WALK_TIMEOUT = 1200;
    private boolean tripTentDeducted;
    /**
     *  防止在回归瞬间立即现形。 */
    private int revealDelayTicks;
    /** 中途穿越殖民地时改用“先回小屋、再从固定边界点重新出发”的绕行标记（临时，不持久化）。 */
    private boolean midTripHutDetour;
    private boolean guardsWereInCombat;
    private IToken<?> torchRequestToken;
    private int torchConsumedTotal;
    private int foodConsumedTotal;
    private int tentConsumedTotal;
    private long lastTentDeductDay = -1;
    private long lastRoughWakeDay = -1;
    // ---- 1.0.9-probe: 去程/回程导航诊断（仅 1.21.1 测试版） ----
    private static final int PROBE_HEARTBEAT_TICKS = 100;
    private BlockPos probeDepartNavTarget;
    private BlockPos probeDepartTradeTarget;
    private String probeDepartBranch = "";
    private int probeDepartTicks;
    private int probeDepartHeartbeat;
    private int probeDepartBestDistSq;
    private int probeDepartNoProgressTicks;
    private boolean probeReturnActive;
    private int probeReturnTicks;
    private int probeReturnHeartbeat;
    private int probeReturnBestDistSq;
    private int probeReturnNoProgressTicks;
    // ---- 去程不可达检测与回退（防止目标在封闭房屋/门被堵时无限重试寻路） ----
    /** 最优距离连续这么多刻没有改善，判定目标不可达。 */
    private static final int DEPART_STUCK_TIMEOUT_TICKS = 600;
    /** 寻路已结束且未到达目标的累计刻数达到该值，判定目标不可达。 */
    private static final int DEPART_NAV_FAIL_TIMEOUT_TICKS = 100;
    /** 目标在殖民地外时，最多实际步行这么多刻去边界点；超时后直接进入模拟行程（避免横穿殖民地时被建筑/围栏长期卡住）。 */
    private static final int DEPART_BORDER_MAX_WALK_TICKS = 600;
    private static final int DEPART_BORDER_NO_PROGRESS_TICKS = 300;
    private static final int DEPART_BORDER_NAV_FAIL_TICKS = 60;
    /** 本次行程里已经判定不可达的导航目标：后续同目标副本直接按就地/消失模拟处理。 */
    private final Set<BlockPos> unreachableTargets = new HashSet<>();
    private BlockPos departWatchTarget;
    private int departWatchBestDistSq;
    private int departWatchNoProgressTicks;
    private int departWatchNavFailTicks;
    private int departWatchTotalTicks;
    // ---- 去程原地停留处理：3 秒重寻路；再次 3 秒沿线传送整个商队 ----
    private static final int DEPART_STILL_TICKS = 60;
    private BlockPos departStillPos;
    private BlockPos departStillTarget;
    private long departStillSince;
    private boolean departStillRepathed;

    public EntityAIWorkCaravanLeader(final JobCaravanLeader job)
    {
        super(job);

        // 参照 AbstractEntityAICrafting 的接线：IDLE 且 hasWorkToDo() → START_WORKING → decide()。
        super.registerTargets(
            new AITarget<IAIState>(AIWorkerState.IDLE,
                (IBooleanConditionSupplier) this::hasWorkToDo,
                (IStateSupplier<IAIState>) () -> AIWorkerState.START_WORKING, 20),
            // （原实现只在有活干时才会进入 START_WORKING → decide，空闲时永远停在 IDLE）。
            new AITarget<IAIState>(AIWorkerState.IDLE,
                (IBooleanConditionSupplier) () -> !hasWorkToDo(),
                (IStateSupplier<IAIState>) () -> CaravanState.WANDER, 20),
            new AITarget<IAIState>(AIWorkerState.START_WORKING, (IStateSupplier<IAIState>) this::decide, 5),
            new AITarget<IAIState>(CaravanState.PREPARE, (IStateSupplier<IAIState>) this::prepareForTrip, STATE_TICK),
            new AITarget<IAIState>(CaravanState.DEPART, (IStateSupplier<IAIState>) this::depart, STATE_TICK),
            new AITarget<IAIState>(CaravanState.TRADE, (IStateSupplier<IAIState>) this::tradeAtWorkstation, STATE_TICK),
            new AITarget<IAIState>(CaravanState.GOTO_HUT, (IStateSupplier<IAIState>) this::goToHut, STATE_TICK),
            new AITarget<IAIState>(CaravanState.AWAY, (IStateSupplier<IAIState>) this::stayAway, STATE_TICK),
            new AITarget<IAIState>(CaravanState.RETURN, (IStateSupplier<IAIState>) this::returnFromTrip, STATE_TICK),
            new AITarget<IAIState>(CaravanState.WANDER, (IStateSupplier<IAIState>) this::wander, STATE_TICK));

        worker.setCanPickUpLoot(true);
        refreshSpeedBonus();
        worker.setCitizenExperienceHandler(
            new CaravanExperienceHandler(worker, worker.getCitizenExperienceHandler()));
    }

    @Override
    public Class<BuildingCaravanLeader> getExpectedBuildingClass()
    {
        return BuildingCaravanLeader.class;
    }

    /**
     * 是否有事可做：消失中、已有行程、或交易列表中存在可用（非禁用）订单。
     * 空闲时若为 false，IDLE → START_WORKING 不会触发，decide() 接单逻辑不会执行。
     */
    public boolean hasWorkToDo()
    {
        if (job.isAway() || job.hasActiveTrip())
        {
            return true;
        }
        if (isDayStart() && !canAccessHutStorage())
        {
            return true;
        }
        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        return module != null && module.hasWorkableOffers();
    }

    /** 消失期间不允许被打断（如被召回）。 */
    @Override
    public boolean canBeInterrupted()
    {
        return !job.isAway();
    }

    /**
     * 主决策点：领取全部可用订单 → PREPARE。背包满时先 RETURN 入库。
     */
    protected IAIState decide()
    {
        refreshSpeedBonus();
        if (job.isAway())
        {
            updateLeaderStatus(CaravanStatus.TRADING);
            return CaravanState.AWAY;
        }

        if (!job.hasActiveTrip())
        {
            acquireOrderFromBuilding();
            if (!job.hasActiveTrip())
            {
                if (isDayStart() && !canAccessHutStorage())
                {
                    return CaravanState.GOTO_HUT;
                }
                return CaravanState.WANDER;
            }
        }

        if (!hasAnyCaravanSpace())
        {
            return CaravanState.RETURN;
        }
        return CaravanState.PREPARE;
    }

    private IAIState wander()
    {
        // 无交易时不再检查/请求消耗品（帐篷、火把、食物）。
        // 只有进入 PREPARE（有需要执行的交易）后才会检查，避免空闲时频繁请求。
        if (hasWorkToDo())
        {
            wanderTarget = null;
            return AIWorkerState.IDLE;
        }
        if (wanderTarget == null
            || worker.blockPosition().distSqr(wanderTarget) <= 4
            || (wanderTimer += STATE_TICK) >= 80)
        {
            wanderTimer = 0;
            wanderTarget = randomHutPoint();
            walkToUnSafePos(wanderTarget);
        }
        return CaravanState.WANDER;
    }

    private void wanderNearHut()
    {
        if ((wanderTimer += STATE_TICK) < 100)
        {
            return;
        }
        wanderTimer = 0;
        final BlockPos target = randomHutPoint();
        walkToUnSafePos(target);
    }

    /** 小屋附近随机点（水平方向 ±WANDER_RADIUS，保持在小屋存储范围内）。 */
    private BlockPos randomHutPoint()
    {
        return building.getPosition().offset(
            world.random.nextInt(WANDER_RADIUS * 2 + 1) - WANDER_RADIUS,
            0,
            world.random.nextInt(WANDER_RADIUS * 2 + 1) - WANDER_RADIUS);
    }

    /** 读取市民某项属性的等级（无数据时返回 0）。 */
    private int getSkillLevel(final Skill skill)
    {
        final ICitizenData data = job.getCitizen();
        return data != null ? data.getCitizenSkillHandler().getLevel(skill) : 0;
    }

    /**
     * 参考 JobDeliveryman.onLevelUp：向 MOVEMENT_SPEED 添加 ADD_VALUE 修饰符，
     * 数值 = 敏捷等级 × 0.003（基础速度 0.3，EntityCitizen.getSpeed 上限 0.5）。
     */
    private void refreshSpeedBonus()
    {
        final int agility = getSkillLevel(Skill.Agility);
        if (agility == lastAgilityLevel)
        {
            return;
        }
        lastAgilityLevel = agility;
        // 与 minecolonies 快递员共用的修饰符 ID：重复添加时自动替换旧值。
        final AttributeModifier modifier = new AttributeModifier(
            CitizenConstants.SKILL_BONUS_ADD_NAME,
            agility * 0.003D,
            AttributeModifier.Operation.ADD_VALUE);
        AttributeModifierUtils.addModifier(worker, modifier, Attributes.MOVEMENT_SPEED);
    }

    /** 每日例行回小屋：走到小屋方块附近后回到待机。 */
    private IAIState goToHut()
    {
        job.setDisplayPhase(JobCaravanLeader.AwayPhase.RETURNING);
        if (walkToBuilding())
        {
            return AIWorkerState.IDLE;
        }
        return CaravanState.GOTO_HUT;
    }

    /** 是否为“白天开始”（dayTime 0~99，即日出后约 5 秒内）。 */
    private boolean isDayStart()
    {
        // gameTime 不跳，二者偏差会永久累积，导致商队作息错乱。
        return world.getDayTime() % 24000L < 100L;
    }

    /** 是否已在小屋“存储容器”旁（半径 6 格内，只有此处才允许存取小屋存储）。 */
    private boolean canAccessHutStorage()
    {
        return worker.blockPosition().distSqr(building.getPosition()) <= STORAGE_RANGE_SQUARED;
    }

    /**
     * 领取订单（请求链重构）：只领取“当前层级”的交易——
     * 由模块 {@code getCurrentTradeIndex} 决定：
     * 深层优先选择“售出物已齐备”的请求链交易（如 木棍已到 → 执行 木棍→绿宝石；
     * 绿宝石已到 → 执行 绿宝石→雕纹石砖），无链交易时执行绿宝石存量补充交易；
     * 每次出行只带当前层级，避免残留上一轮交易任务。
     */
    private void acquireOrderFromBuilding()
    {
        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module == null)
        {
            return;
        }
        resetDepartWatch();

        final List<Integer> tradeIndices = module.getCurrentTradeIndices();
        if (tradeIndices.isEmpty())
        {
            job.getTrip().clear();
            return;
        }
        final List<TripTrade> offers = new ArrayList<>();
        for (final int tradeIndex : tradeIndices)
        {
            final int copies = module.getCurrentTradeCopies(tradeIndex);
            final var offer = module.getOffer(tradeIndex);
            final BlockPos target = module.getOfferWorkstation(tradeIndex);
            final VillagerTradeEntry villager = module.getVillagerForOffer(tradeIndex);
            if (offer == null || target == null)
            {
                continue;
            }
            for (int copy = 0; copy < copies; copy++)
            {
                offers.add(new TripTrade(
                    villager != null ? villager.villagerId() : null,
                    tradeIndex,
                    new com.example.caravan.item.TradeRecord(target, new ArrayList<>(offer.costs()), offer.result()),
                    TripStatus.PENDING));
            }
        }
        if (!offers.isEmpty())
        {
            job.startTrip(offers);
            module.setTripActive(true);
            tripTentDeducted = false; // 每轮行程重置出发扣耐久标记。
            torchConsumedTotal = 0;
            foodConsumedTotal = 0;
            tentConsumedTotal = 0;
        }
        else
        {
            job.getTrip().clear();
            module.setTripActive(false);
        }
    }

    /**
     * 参照 minecolonies 的 CitizenSleepHandler.shouldGoSleep 时间窗口：
     * 默认 dayTime ≥ 12600（19:00）进入睡眠，研究 WORK_LONGER（工作更久）
     * 每级把入睡时间延后 1000 刻；dayTime = 0（6:00）醒来。
     */
    /** 殖民地工作时间结束（入睡）时刻：默认 12600，WORK_LONGER 研究每级延后 1000 刻。 */
    private long sleepStartTime()
    {
        double sleepStart = 12600.0;
        try
        {
            final var effects = job.getColony().getResearchManager().getResearchEffects();
            final double longer = effects.getEffectStrength(ResearchConstants.WORK_LONGER);
            if (longer > 0)
            {
                sleepStart += longer * 1000.0;
            }
        }
        catch (final Exception ignored)
        {
            // 研究系统未就绪时使用默认入睡时间。
        }
        return (long) sleepStart;
    }

    /**
     * 动态的白天长度计算（getNightTime = 6000 + 白天长度/2，夏季日落更晚、
     * 冬季更早）；未安装时回退原版日落 12000。
     */
    private long sunsetTime()
    {
        try
        {
            return com.teamtea.eclipticseasons.api.util.EclipticUtil.getNightTime(world);
        }
        catch (final Throwable ignored)
        {
            return 12000L;
        }
    }

    /**
     * <ol>
     *   <li>领袖背包已有帐篷 → 由外层按“帐篷 + 售出品就绪”判定出发条件；</li>
     *   <li>否则小屋存储有帐篷 → 移入领袖背包（领袖背包满时先把一个物品移到
     *       商队成员背包；所有成员满/无成员 → 移到小屋存储腾位）；</li>
     *   <li>小屋无帐篷 → 检查请求系统（checkIfRequestForItemExistOrCreate 自带
     *       防重：已有帐篷请求则等待送达，无则发起请求）。</li>
     * </ol>
     */
    private void checkTentAndPrepare()
    {
        checkFoodAndTorch();
        final int target = targetTentCount();
        final int inCaravan = countTentsInCaravan();
        if (inCaravan >= target)
        {
            cancelTentRequestIfOpen();
            extractAllForTrip();
            return;
        }
        // 从小屋存储按差额提取到领袖背包（满则腾位；成员/小屋兜底）。
        extractTentsFromHut();
        // 领取帐篷后按最新差额创建/复用请求（建筑请求，送达小屋存储后由本 AI 提取）。
        requestTentByDifference();
        // 每殖民地刻按差额从小屋提取交易品（出发等待期间持续补齐）。
        extractAllForTrip();
    }

    /**
     * <ul>
     *   <li>请求挂在建筑（requester = 小屋）上，快递员把帐篷送到小屋存储，
     *       不会让市民进入 NEEDS_ITEM 状态，本 AI 可持续执行提取；</li>
     *   <li>弹性数量 1..差额（满耐久帐篷才匹配，仓库部分送达后按新差额重建）；</li>
     *   <li>已有打开请求则等待送达；请求结束后允许按新差额重新创建。</li>
     * </ul>
     */
    private void requestTentByDifference()
    {
        final int missing = targetTentCount() - countTentsInCaravan();
        final IRequestManager manager = job.getColony().getRequestManager();
        if (missing <= 0)
        {
            cancelTentRequestIfOpen();
            return;
        }
        if (manager == null)
        {
            return;
        }
        if (tentRequestToken != null && isOpenRequest(manager, tentRequestToken))
        {
            return; // 已有打开请求，等待送达。
        }
        tentRequestToken = null;
        // 请求系统中已有足够的帐篷请求（例如本 AI 记录的 token 失效但请求仍在）时不重复创建。
        if (countOpenRequests(new ItemStack(com.example.caravan.CaravanMod.CARAVAN_TENT.get())) >= missing)
        {
            return;
        }
        try
        {
            final ItemStack tent = new ItemStack(com.example.caravan.CaravanMod.CARAVAN_TENT.get());
            final IToken<?> token = manager.createAndAssignRequest(
                building.getRequester(),
                new com.minecolonies.api.colony.requestsystem.requestable.Stack(
                    tent, missing, 1));
            tentRequestToken = token;
        }
        catch (final Exception ignored)
        {
            // 请求失败不阻塞备货。
        }
    }

    /** 帐篷已满足时取消残留的差额请求（异常安全）。 */
    private void cancelTentRequestIfOpen()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (tentRequestToken == null)
        {
            return;
        }
        try
        {
            if (manager != null && isOpenRequest(manager, tentRequestToken))
            {
                manager.updateRequestState(tentRequestToken, RequestState.CANCELLED);
            }
        }
        catch (final Exception ignored)
        {
            // 令牌可能已失效。
        }
        tentRequestToken = null;
    }

    /**
     * <ul>
     *   <li>食物：统计商队物品栏中菜单食物的组数差额，不创建请求
     *       ——仿照帐篷/火把，先从小屋存储按差额提取到物品栏
     *       （菜单模块 RestaurantMenuModule 的 onColonyTick 会按最低存量自动补货）；</li>
     *   <li>火把：按目标组数 × 64 计算差额，从商队小屋提取差额，仍不足时创建差额请求。</li>
     * </ul>
     */
    private void checkFoodAndTorch()
    {
        extractFoodsFromHut();
        extractTorchesFromHut();
        requestTorchByDifference();
    }

    private int targetFoodStacks()
    {
        try
        {
            final var stock = building.getFirstModuleOccurance(
                com.example.caravan.colony.buildings.modules.CaravanStockModule.class);
            return stock != null ? Math.max(0, stock.getFoodCarryCount()) : 2;
        }
        catch (final Exception ignored)
        {
            return 2;
        }
    }

    private int targetTorchStacks()
    {
        try
        {
            final var stock = building.getFirstModuleOccurance(
                com.example.caravan.colony.buildings.modules.CaravanStockModule.class);
            return stock != null ? Math.max(0, stock.getTorchCarryCount()) : 2;
        }
        catch (final Exception ignored)
        {
            return 2;
        }
    }

    private int countFoodInCaravan()
    {
        try
        {
            final var menu = building.getFirstModuleOccurance(
                com.minecolonies.core.colony.buildings.modules.RestaurantMenuModule.class);
            if (menu == null || menu.getMenu().isEmpty())
            {
                return 0;
            }
            int total = 0;
            for (final InventoryCitizen inventory : allCaravanInventories())
            {
                for (int slot = 0; slot < inventory.getSlots(); slot++)
                {
                    final ItemStack stack = inventory.getStackInSlot(slot);
                    for (final com.minecolonies.api.crafting.ItemStorage food : menu.getMenu())
                    {
                        if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, food.getItemStack()))
                        {
                            total += stack.getCount();
                            break;
                        }
                    }
                }
            }
            return total;
        }
        catch (final Exception ignored)
        {
            return 0;
        }
    }

    private int countFoodAvailable()
    {
        int count = countFoodInCaravan();
        try
        {
            final var menu = building.getFirstModuleOccurance(
                com.minecolonies.core.colony.buildings.modules.RestaurantMenuModule.class);
            if (menu == null || menu.getMenu().isEmpty())
            {
                return count;
            }
            final IItemHandler hut = building.getItemHandlerCap((Direction) null);
            if (hut != null)
            {
                for (int slot = 0; slot < hut.getSlots(); slot++)
                {
                    final ItemStack stack = hut.getStackInSlot(slot);
                    for (final com.minecolonies.api.crafting.ItemStorage food : menu.getMenu())
                    {
                        if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, food.getItemStack()))
                        {
                            count += stack.getCount();
                            break;
                        }
                    }
                }
            }
        }
        catch (final Exception ignored)
        {
            // 数据未就绪时只统计背包。
        }
        return count;
    }

    /**
     * 到领袖/成员背包（优先领袖，放不下依次转成员，仍放不下放回小屋）。
     */
    private void extractFoodsFromHut()
    {
        if (!canAccessHutStorage())
        {
            return;
        }
        final int target = targetFoodStacks() * 64;
        int need = target - countFoodInCaravan();
        if (need <= 0)
        {
            return;
        }
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return;
        }
        final var menu = building.getFirstModuleOccurance(
            com.minecolonies.core.colony.buildings.modules.RestaurantMenuModule.class);
        if (menu == null || menu.getMenu().isEmpty())
        {
            return;
        }
        for (int slot = 0; slot < hut.getSlots() && need > 0; slot++)
        {
            final ItemStack stack = hut.getStackInSlot(slot);
            boolean isMenuFood = false;
            for (final com.minecolonies.api.crafting.ItemStorage food : menu.getMenu())
            {
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, food.getItemStack()))
                {
                    isMenuFood = true;
                    break;
                }
            }
            if (!isMenuFood)
            {
                continue;
            }
            if (!worker.getInventoryCitizen().hasSpace())
            {
                freeLeaderSlot();
            }
            final ItemStack extracted = hut.extractItem(slot, Math.min(need, stack.getCount()), false);
            if (extracted.isEmpty())
            {
                continue;
            }
            ItemStack remaining = insertIntoInventory(worker.getInventoryCitizen(), extracted);
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                if (remaining.isEmpty())
                {
                    break;
                }
                remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
            }
            if (!remaining.isEmpty())
            {
                hut.insertItem(slot, remaining, false);
            }
            need -= extracted.getCount() - remaining.getCount();
        }
    }

    private void extractTorchesFromHut()
    {
        if (!canAccessHutStorage())
        {
            return;
        }
        final int target = targetTorchStacks() * 64;
        int need = target - countTorchesInCaravan();
        if (need <= 0)
        {
            return;
        }
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return;
        }
        for (int slot = 0; slot < hut.getSlots() && need > 0; slot++)
        {
            final ItemStack stack = hut.getStackInSlot(slot);
            if (stack.getItem() != Items.TORCH)
            {
                continue;
            }
            if (!worker.getInventoryCitizen().hasSpace())
            {
                freeLeaderSlot();
            }
            final ItemStack extracted = hut.extractItem(slot, Math.min(need, stack.getCount()), false);
            if (extracted.isEmpty())
            {
                continue;
            }
            ItemStack remaining = insertIntoInventory(worker.getInventoryCitizen(), extracted);
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                if (remaining.isEmpty())
                {
                    break;
                }
                remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
            }
            if (!remaining.isEmpty())
            {
                hut.insertItem(slot, remaining, false);
            }
            need -= extracted.getCount() - remaining.getCount();
        }
    }

    private void requestTorchByDifference()
    {
        final int target = targetTorchStacks() * 64;
        final int missing = target - countTorchesInCaravan() - countInHut(new ItemStack(Items.TORCH));
        final IRequestManager manager = job.getColony().getRequestManager();
        if (missing <= 0)
        {
            cancelTorchRequestIfOpen();
            return;
        }
        if (manager == null)
        {
            return;
        }
        if (torchRequestToken != null && isOpenRequest(manager, torchRequestToken))
        {
            return; // 已有打开请求，等待送达。
        }
        torchRequestToken = null;
        // 请求系统中已有足够的火把请求时不重复创建。
        if (countOpenRequests(new ItemStack(Items.TORCH)) >= missing)
        {
            return;
        }
        try
        {
            final ItemStack torch = new ItemStack(Items.TORCH);
            final IToken<?> token = manager.createAndAssignRequest(
                building.getRequester(),
                new com.minecolonies.api.colony.requestsystem.requestable.Stack(
                    torch, missing, 1));
            torchRequestToken = token;
        }
        catch (final Exception ignored)
        {
            // 请求失败不阻塞备货。
        }
    }

    /**
     * 统计请求系统中（本建筑发起的）已有打开请求里某物品的数量总和。
     * 用于在创建新请求前判断是否已有足够的同物品请求，避免重复请求。
     */
    private int countOpenRequests(final ItemStack sample)
    {
        try
        {
            int total = 0;
            for (final IRequest<?> request : building.getOpenRequests(-1))
            {
                if (request.getRequest() instanceof com.minecolonies.api.colony.requestsystem.requestable.Stack stack
                    && stack.matches(sample))
                {
                    total += stack.getCount();
                }
            }
            return total;
        }
        catch (final Throwable ignored)
        {
            return 0;
        }
    }

    /**
     * 备货完成（交易品就绪）但消耗品不足无法出发时，向殖民地玩家发送一次提示。
     */
    private void notifySupplyShortage()
    {
        try
        {
            final int tents = Math.max(0, targetTentCount() - countTentsAvailable());
            final int torches = Math.max(0, targetTorchStacks() * 64
                - countTorchesInCaravan() - countInHut(new ItemStack(Items.TORCH)));
            final int food = Math.max(0, targetFoodStacks() * 64 - countFoodAvailable());
            final net.minecraft.network.chat.Component message = net.minecraft.network.chat.Component.translatable(
                    "com.caravan.chat.supply_shortage", tents, torches, food)
                .withStyle(ChatFormatting.GRAY);
            for (final net.minecraft.world.entity.player.Player player : job.getColony().getMessagePlayerEntities())
            {
                player.sendSystemMessage(message);
            }
        }
        catch (final Throwable ignored)
        {
            // 提示失败不影响备货。
        }
    }

    private void cancelTorchRequestIfOpen()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (torchRequestToken == null)
        {
            return;
        }
        try
        {
            if (manager != null && isOpenRequest(manager, torchRequestToken))
            {
                manager.updateRequestState(torchRequestToken, RequestState.CANCELLED);
            }
        }
        catch (final Exception ignored)
        {
            // 令牌可能已失效。
        }
        torchRequestToken = null;
    }

    /** 商队物品栏（领袖 + 健康成员）中的火把总数。 */
    private int countTorchesInCaravan()
    {
        int count = 0;
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                final ItemStack stack = inventory.getStackInSlot(slot);
                if (stack.getItem() == Items.TORCH)
                {
                    count += stack.getCount();
                }
            }
        }
        return count;
    }

    /**
     * 优先放入领袖背包，放不下则依次放入商队成员背包，仍放不下则放回小屋。
     * 返回实际提取到背包中的帐篷数量。
     */
    private int extractTentsFromHut()
    {
        if (!canAccessHutStorage())
        {
            return 0;
        }
        final int need = targetTentCount() - countTentsInCaravan();
        if (need <= 0)
        {
            return 0;
        }
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return 0;
        }
        int extractedCount = 0;
        for (int slot = 0; slot < hut.getSlots() && extractedCount < need; slot++)
        {
            final ItemStack stack = hut.getStackInSlot(slot);
            if (stack.getItem() != com.example.caravan.CaravanMod.CARAVAN_TENT.get())
            {
                continue;
            }
            if (!worker.getInventoryCitizen().hasSpace())
            {
                freeLeaderSlot();
            }
            final ItemStack extracted = hut.extractItem(
                slot, Math.min(need - extractedCount, stack.getCount()), false);
            if (extracted.isEmpty())
            {
                continue;
            }
            ItemStack remaining = insertIntoInventory(worker.getInventoryCitizen(), extracted);
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                if (remaining.isEmpty())
                {
                    break;
                }
                remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
            }
            if (!remaining.isEmpty())
            {
                // 领袖与所有成员均放不下 → 放回小屋存储。
                hut.insertItem(slot, remaining, false);
            }
            extractedCount += extracted.getCount() - remaining.getCount();
        }
        return extractedCount;
    }

    private int countTentsInHut()
    {
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return 0;
        }
        int count = 0;
        for (int slot = 0; slot < hut.getSlots(); slot++)
        {
            if (hut.getStackInSlot(slot).getItem() == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
            {
                count += hut.getStackInSlot(slot).getCount();
            }
        }
        return count;
    }

    /** 商队领袖背包中是否已携带商队帐篷。 */
    private boolean hasTentInLeaderInventory()
    {
        final InventoryCitizen inventory = worker.getInventoryCitizen();
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            if (inventory.getStackInSlot(slot).getItem()
                == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
            {
                return true;
            }
        }
        return false;
    }

    private int targetTentCount()
    {
        try
        {
            final var settings = building.getFirstModuleOccurance(
                com.example.caravan.colony.buildings.modules.CaravanStockModule.class);
            return settings != null ? Math.max(0, settings.getTentCarryCount()) : 1;
        }
        catch (final Exception ignored)
        {
            return 1;
        }
    }

    /** 领袖 + 成员背包中的帐篷总数。 */
    private int countTentsInCaravan()
    {
        int count = 0;
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                if (inventory.getStackInSlot(slot).getItem()
                    == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
                {
                    count += inventory.getStackInSlot(slot).getCount();
                }
            }
        }
        return count;
    }

    private int countTentsAvailable()
    {
        int count = countTentsInCaravan();
        // 读取小屋容器不需要靠近（只有提取才需要），确保出发条件检测
        // 覆盖 领袖背包 + 成员背包 + 小屋存储 三处。
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut != null)
        {
            for (int slot = 0; slot < hut.getSlots(); slot++)
            {
                if (hut.getStackInSlot(slot).getItem()
                    == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
                {
                    count += hut.getStackInSlot(slot).getCount();
                }
            }
        }
        return count;
    }

    /**
     * 把一个非帐篷物品移到商队成员背包（按成员顺序，第一个有空间的成员）；
     * 所有成员背包均满或没有成员 → 把该物品移到小屋存储。
     */
    private void freeLeaderSlot()
    {
        final InventoryCitizen inventory = worker.getInventoryCitizen();
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            final ItemStack stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty() || stack.getItem() == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
            {
                continue;
            }
            // 优先移入商队成员背包（扩展物品栏）。
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                final ItemStack remaining = insertIntoInventory(member.getInventoryCitizen(), stack);
                if (remaining.isEmpty())
                {
                    inventory.setStackInSlot(slot, ItemStack.EMPTY);
                    inventory.markDirty();
                    return;
                }
            }
            // 无成员 / 成员背包均满 → 移到小屋存储。
            if (canAccessHutStorage())
            {
                final IItemHandler hut = building.getItemHandlerCap((Direction) null);
                if (hut != null)
                {
                    final ItemStack moved = inventory.extractItem(slot, stack.getCount(), false);
                    if (!moved.isEmpty())
                    {
                        final ItemStack rest = insertIntoHandler(hut, moved);
                        if (!rest.isEmpty())
                        {
                            inventory.insertItem(slot, rest, false);
                        }
                    }
                }
            }
            return;
        }
    }

    /** 把物品放入指定物品栏（handler），返回未能放下的剩余部分（空栈 = 全部放入）。 */
    private static ItemStack insertIntoHandler(final IItemHandler handler, final ItemStack stack)
    {
        ItemStack remaining = stack.copy();
        for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++)
        {
            remaining = handler.insertItem(slot, remaining, false);
        }
        return remaining;
    }

    /**
     * <ul>
     *   <li>扎营（sleepRest 入睡）时（actuallyDeduct=true）按商队人数实际扣除耐久
     *       （耐久归零时帐篷消失）；</li>
     *   <li>出发时（actuallyDeduct=false）仅播报 debug 信息，不扣除耐久
     *       （机制修改：取消出发时的耐久损耗）。</li>
     * </ul>
     */
    private void deductTentDurability(final boolean actuallyDeduct)
    {
        final int x = 1 + caravanMembers().size()
            + CaravanGuardHelper.caravanGuardCitizens(job.getColony()).size();
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                final ItemStack stack = inventory.getStackInSlot(slot);
                if (stack.getItem() == com.example.caravan.CaravanMod.CARAVAN_TENT.get())
                {
                    if (actuallyDeduct)
                    {
                        stack.setDamageValue(stack.getDamageValue() + x);
                        if (stack.getDamageValue() >= stack.getMaxDamage())
                        {
                            stack.setCount(0);
                            tentConsumedTotal++;
                        }
                        // 实体卸载/重载后帐篷耐久会回退到旧值，必须标记背包 dirty。
                        inventory.markDirty();
                    }
                    return;
                }
            }
        }
    }

    /**
     * <ol>
     *   <li>时间 ≥ 殖民地工作时间 或 时间 < 100 刻（凌晨）：停止移动——
     *       有帐篷=扎营中，无帐篷=露宿中；</li>
     *   <li>100 ≤ 时间 < 工作时间且 ≥ 日落：状态为移动中（旅行/夜行）且有火把 → 夜行中
     *       （每殖民地刻消耗 1 火把）；无火把 → 按第 1 条扎营/露宿（停止移动）；</li>
     *   <li>100 ≤ 时间 < 日落：恢复移动（旅行中）——扎营中醒来扣帐篷耐久，
     *       露宿中醒来提升患病概率。</li>
     * </ol>
     * 状态变化时输出“当前时间XXX刻，商队状态[YYY]”并同步客户端。
     */
    private JobCaravanLeader.CampStatus decideCampStatus()
    {
        // gameTime 不变，用 gameTime 判定会导致扎营/醒来时刻随偏差漂移）。
        final long dayTime = world.getDayTime() % 24000L;
        final JobCaravanLeader.CampStatus previous = job.getCampStatus();
        final boolean hasTent = countTentsInCaravan() > 0;
        final boolean hasTorch = hasAnyTorchInCaravan();
        final JobCaravanLeader.CampStatus status;
        // 第 1 条：殖民地工作时间结束，或凌晨（< 100 刻，尚未“天亮”）——
        // 停止移动（扎营/露宿）。
        if (dayTime >= sleepStartTime() || dayTime < 100)
        {
            status = hasTent ? JobCaravanLeader.CampStatus.CAMP : JobCaravanLeader.CampStatus.ROUGH;
        }
        else if (dayTime >= sunsetTime())
        {
            // 第 2 条：夜行窗口（日落 ~ 工作时间结束）。
            if (hasTorch
                && (previous == JobCaravanLeader.CampStatus.TRAVEL
                    || previous == JobCaravanLeader.CampStatus.NIGHT_TRAVEL))
            {
                // 有火把且商队在移动：夜行中，每殖民地刻消耗 1 火把。
                if (consumeOneTorch())
                {
                    torchConsumedTotal++;
                }
                status = JobCaravanLeader.CampStatus.NIGHT_TRAVEL;
            }
            else
            {
                // 无火把（或已扎营/露宿）→ 停止移动，按帐篷扎营/露宿。
                status = hasTent ? JobCaravanLeader.CampStatus.CAMP : JobCaravanLeader.CampStatus.ROUGH;
            }
        }
        else
        {
            // 第 3 条：白天（100 刻 ~ 日落）→ 恢复移动。
            status = JobCaravanLeader.CampStatus.TRAVEL;
            final long day = world.getGameTime() / 24000L;
            if (previous == JobCaravanLeader.CampStatus.CAMP)
            {
                // 扎营醒来：执行帐篷耐久降低机制（每天一次）。
                if (lastTentDeductDay != day)
                {
                    lastTentDeductDay = day;
                    deductTentDurability(true);
                }
            }
            else if (previous == JobCaravanLeader.CampStatus.ROUGH)
            {
                // 露宿醒来：执行疾病概率提升机制（每天一次，每人 +5%）。
                raiseIllnessChanceForAll();
            }
        }
        if (status != previous)
        {
            job.setCampStatus(status);
            building.markDirty();
        }
        return status;
    }

    private void raiseIllnessChanceForAll()
    {
        final long day = world.getGameTime() / 24000L;
        if (day == lastRoughWakeDay)
        {
            return; // 同一天只提升一次。
        }
        lastRoughWakeDay = day;
        addIllnessChance(worker.getCitizenData());
        for (final AbstractEntityCitizen member : caravanMembers())
        {
            addIllnessChance(member.getCitizenData());
        }
    }

    /**
     * 商队自行进食：每个成员饱食度低于阈值时，直接从商队任意一人的物品栏中
     * 食用【菜单】页选定的食物（接入本体 FoodUtils 进食代码），吃到目标值为止。
     *
     * <p>阈值来源（MineColonies 1.1.1420 把饱食度上限从 20 提到 60，食物回复量也
     * 大幅上调，写死的绝对值会失去原有含义）：统一按"有效上限的 30% 触发、
     * 吃到上限的 90%"，即旧版 20 上限下的 6 与 18。</p>
     * <ul>
     *   <li><b>未装 PathingEdition</b>：有效上限 = 本体的 {@link ICitizenData#MAX_SATURATION}
     *       （1.1.1420 为 60 → 低于 18 触发、吃到 54）。</li>
     *   <li><b>装了 PathingEdition</b>：它用 {@code CitizenDataMixinForLeisure} 覆写了
     *       {@code increaseSaturation}，真实上限变成它自己的配置
     *       {@code PathingConfig.maxSaturation}（默认 40，范围 10~100），
     *       此时跟随该配置换算（默认 40 → 低于 12 触发、吃到 36）。</li>
     * </ul>
     */
    private void feedCaravanFromSupplies()
    {
        try
        {
            final var menu = building.getFirstModuleOccurance(
                com.minecolonies.core.colony.buildings.modules.RestaurantMenuModule.class);
            if (menu == null || menu.getMenu().isEmpty())
            {
                return;
            }
            final double eatBelow = caravanEatBelowSaturation();
            final double eatTarget = caravanEatTargetSaturation();
            final List<AbstractEntityCitizen> caravan = new ArrayList<>();
            caravan.add(worker);
            caravan.addAll(caravanMembers());
            caravan.addAll(CaravanGuardHelper.caravanGuardCitizens(job.getColony()));
            for (final AbstractEntityCitizen member : caravan)
            {
                final ICitizenData data = member.getCitizenData();
                if (data == null)
                {
                    continue;
                }
                // 或商队物品栏无菜单食物（每次吃 1 个，防止单次进食后仍饥饿）。
                final double saturation;
                try
                {
                    saturation = ((com.minecolonies.core.colony.CitizenData) data).getSaturation();
                }
                catch (final Exception ignored)
                {
                    continue;
                }
                if (saturation >= eatBelow)
                {
                    continue; // 饱食度足够，无需进食。
                }
                int eaten = 0;
                double current = saturation;
                while (current < eatTarget && eaten < 32)
                {
                    boolean fedOne = false;
                    for (final InventoryCitizen inventory : allCaravanInventories())
                    {
                        final int foodSlot = findMenuFoodSlot(inventory, menu.getMenu());
                        if (foodSlot < 0)
                        {
                            continue;
                        }
                        final ItemStack food = inventory.getStackInSlot(foodSlot).copy();
                        food.setCount(1);
                        // 进食前保存食物名（consumeFood 会消耗该栈，之后再读会显示“空气”）。
                        final String foodName = food.getHoverName().getString();
                        inventory.extractItem(foodSlot, 1, false);
                        inventory.markDirty();
                        // 必须用 ItemStackUtils.consumeFood（内部先按 minecolonies
                        // FoodUtils.getFoodValue 增加市民饱食度，再消耗食物）。
                        final double beforeSaturation = current;
                        com.minecolonies.api.util.ItemStackUtils.consumeFood(food, member, null);
                        eaten++;
                        fedOne = true;
                        break;
                    }
                    if (!fedOne)
                    {
                        break; // 商队物品栏无菜单食物。
                    }
                    try
                    {
                        current = ((com.minecolonies.core.colony.CitizenData) data).getSaturation();
                    }
                    catch (final Exception ignored3)
                    {
                        current = eatTarget; // 读取失败视为已吃饱，结束本轮。
                    }
                }
                foodConsumedTotal += eaten;
            }
        }
        catch (final Exception ignored)
        {
            // 进食失败不阻塞模拟。
        }
    }

    /** PathingEdition 的 modId：它会覆写市民饱食度上限，此时不能用本体的 MAX_SATURATION。 */
    private static final String PATHING_EDITION_MODID = "colonypathingedition";

    /** PathingEdition 提供有效饱食度上限的配置类。 */
    private static final String PATHING_EDITION_CONFIG_CLASS =
        "com.arxyt.colonypathingedition.core.config.PathingConfig";

    /** 读不到 PathingEdition 配置时的兜底（其 maxSaturation 的默认值）。 */
    private static final double PATHING_EDITION_DEFAULT_SATURATION = 40.0D;

    /** 读不到本体常量时的兜底上限（= MineColonies 1.1.1420+ 的 MAX_SATURATION；旧版为 20）。 */
    private static final double FALLBACK_MAX_SATURATION = 60.0D;

    /**
     * 运行时读取 {@link ICitizenData#MAX_SATURATION}。
     *
     * <p>必须用反射而不是直接引用：它是 {@code static final int} 编译期常量，
     * 本项目按 MineColonies 1.1.1285 编译（那时是 20），直接引用会把 20 内联进字节码，
     * 在 1.1.1420（60）上就失效了。反射取到的是**运行期版本的真实值**。</p>
     */
    private static double citizenMaxSaturation()
    {
        try
        {
            final java.lang.reflect.Field field = ICitizenData.class.getField("MAX_SATURATION");
            final Object value = field.get(null);
            if (value instanceof Number number && number.doubleValue() > 0.0D)
            {
                return number.doubleValue();
            }
        }
        catch (final Throwable ignored)
        {
            // 常量被改名或不可访问时走兜底。
        }
        return FALLBACK_MAX_SATURATION;
    }

    /**
     * 触发进食的饱食度下限 = 有效上限的 30%。
     *
     * <p>旧版（上限 20）的 6 正好是 30%，这里保持同一比例；有效上限由
     * {@link #caravanSaturationCap()} 决定（装了 PathingEdition 时跟随它自己的
     * {@code maxSaturation} 配置，否则用本体的 {@code MAX_SATURATION}）。</p>
     */
    private static double caravanEatBelowSaturation()
    {
        return caravanSaturationCap() * 0.3D;
    }

    /**
     * 吃到该饱食度为止 = 有效上限的 90%。
     *
     * <p>旧版（上限 20）的 18 正好是 90%，这里保持同一比例。</p>
     */
    private static double caravanEatTargetSaturation()
    {
        return caravanSaturationCap() * 0.9D;
    }

    /**
     * 市民饱食度的**有效上限**。
     *
     * <p>装了 PathingEdition 时，它用 {@code CitizenDataMixinForLeisure} 覆写了
     * {@code increaseSaturation}，真实上限是它自己的 {@code PathingConfig.maxSaturation}
     * （默认 40，范围 10~100）；此时本体的 {@code ICitizenData.MAX_SATURATION}（60）
     * 不再代表真实上限，必须跟随它的配置。未装时用本体常量。</p>
     */
    private static double caravanSaturationCap()
    {
        if (isPathingEditionLoaded())
        {
            final double pathingCap = pathingEditionMaxSaturation();
            if (pathingCap > 0.0D)
            {
                return pathingCap;
            }
            // 读不到配置时退回到 PathingEdition 的默认值（40），仍是它接管后的量级。
            return PATHING_EDITION_DEFAULT_SATURATION;
        }
        return citizenMaxSaturation();
    }

    /**
     * 反射读取 PathingEdition 的 {@code PathingConfig.maxSaturation}。
     *
     * <p>该字段是 {@code ModConfigSpec.DoubleValue}，需要再调用 {@code get()}
     * 取当前配置值；PathingEdition 未安装时类不存在，直接返回 -1 由调用方兜底。</p>
     */
    private static double pathingEditionMaxSaturation()
    {
        try
        {
            final Class<?> configClass = Class.forName(PATHING_EDITION_CONFIG_CLASS);
            final java.lang.reflect.Field field = configClass.getField("maxSaturation");
            final Object value = field.get(null);
            if (value instanceof Number number)
            {
                return number.doubleValue();
            }
            if (value instanceof java.util.function.Supplier<?> supplier)
            {
                final Object supplied = supplier.get();
                if (supplied instanceof Number number)
                {
                    return number.doubleValue();
                }
            }
            if (value instanceof net.neoforged.neoforge.common.ModConfigSpec.DoubleValue configValue)
            {
                return configValue.get();
            }
        }
        catch (final Throwable ignored)
        {
            // PathingEdition 未加载或字段改名：由调用方回退默认值。
        }
        return -1.0D;
    }

    private static boolean isPathingEditionLoaded()
    {
        try
        {
            return net.neoforged.fml.ModList.get().isLoaded(PATHING_EDITION_MODID);
        }
        catch (final Throwable ignored)
        {
            return false;
        }
    }

    private int findMenuFoodSlot(
        final InventoryCitizen inventory,
        final java.util.Set<com.minecolonies.api.crafting.ItemStorage> menu)
    {
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            final ItemStack stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty())
            {
                continue;
            }
            for (final com.minecolonies.api.crafting.ItemStorage food : menu)
            {
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, food.getItemStack()))
                {
                    return slot;
                }
            }
        }
        return -1;
    }

    private boolean consumeOneTorch()
    {
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                if (inventory.getStackInSlot(slot).getItem() == Items.TORCH)
                {
                    inventory.extractItem(slot, 1, false);
                    inventory.markDirty();
                    return true;
                }
            }
        }
        return false;
    }

    /** 商队物品栏中是否有火把。 */
    private boolean hasAnyTorchInCaravan()
    {
        return countTorchesInCaravan() > 0;
    }

    private void addIllnessChance(final ICitizenData citizen)
    {
        if (citizen == null || citizen.getCitizenDiseaseHandler().isSick())
        {
            return;
        }
        job.addNightIllnessChance(citizen.getUUID(), 5);
    }

    /**
     * 患病者获得一种 minecolonies 当前数据包中可出现的随机疾病
     * （DiseasesListener.getRandomDisease 按稀有度加权）。
     */
    private int settleNightIllness()
    {
        final Map<UUID, Integer> chances = job.takeNightIllnessChances();
        if (chances.isEmpty())
        {
            return 0;
        }
        int sickCount = 0;
        for (final Map.Entry<UUID, Integer> entry : chances.entrySet())
        {
            final ICitizenData citizen = findCitizenByUUID(entry.getKey());
            if (citizen == null || citizen.getCitizenDiseaseHandler().isSick())
            {
                continue;
            }
            if (world.random.nextInt(100) >= entry.getValue())
            {
                continue; // 未触发。
            }
            try
            {
                final com.minecolonies.core.datalistener.model.Disease disease =
                    com.minecolonies.core.datalistener.DiseasesListener.getRandomDisease(world.random);
                if (disease != null && citizen.getCitizenDiseaseHandler().setDisease(disease))
                {
                    sickCount++;
                }
            }
            catch (final Exception ignored)
            {
                // 疾病系统未就绪时跳过（不影响行程结算）。
            }
        }
        return sickCount;
    }

    /**
     *  售出/获得物品件数、消耗火把/食物/帐篷数量、因无帐篷野营而患病人数。 */
    private void sendTripSummary(final int sickCount)
    {
        try
        {
            int sold = 0;
            int received = 0;
            for (final TripTrade offer : job.getTrip())
            {
                for (final ItemStack cost : offer.trade().costs())
                {
                    sold += cost.getCount();
                }
                if (offer.status() == TripStatus.COMPLETED)
                {
                    received += offer.trade().result().getCount();
                }
            }
            final var message = Component.translatable("com.caravan.trip_summary",
                caravanDisplayNameComponent(), sold, received);
            final List<Component> consumables = new ArrayList<>();
            if (torchConsumedTotal > 0)
            {
                consumables.add(Component.translatable("com.caravan.trip_summary.torches", torchConsumedTotal));
            }
            if (foodConsumedTotal > 0)
            {
                consumables.add(Component.translatable("com.caravan.trip_summary.food", foodConsumedTotal));
            }
            if (tentConsumedTotal > 0)
            {
                consumables.add(Component.translatable("com.caravan.trip_summary.tents", tentConsumedTotal));
            }
            if (!consumables.isEmpty())
            {
                message.append(Component.translatable("com.caravan.trip_summary.consumed_prefix"));
                for (int i = 0; i < consumables.size(); i++)
                {
                    if (i > 0)
                    {
                        message.append(Component.translatable("com.caravan.trip_summary.separator"));
                    }
                    message.append(consumables.get(i));
                }
            }
            if (sickCount > 0)
            {
                message.append(Component.translatable("com.caravan.trip_summary.sick", sickCount));
            }
            final int hungry = job.hungryCount();
            if (hungry > 0)
            {
                message.append(Component.translatable("com.caravan.trip_summary.hungry", hungry));
            }
            final var styledMessage = message.withStyle(ChatFormatting.GRAY);
            for (final var player : world.players())
            {
                player.sendSystemMessage(styledMessage);
            }
        }
        catch (final Exception ignored)
        {
            // 通报失败不影响回归流程。
        }
    }

    /**
     * 按商队小屋建立顺序排序（colony 建筑管理器按注册顺序保存）。
     */
    private int caravanIndex()
    {
        try
        {
            int index = 1;
            for (final com.minecolonies.api.colony.buildings.IBuilding hut :
                job.getColony().getServerBuildingManager().getBuildings().values())
            {
                if (hut == building)
                {
                    return index;
                }
                if (hut instanceof BuildingCaravanLeader)
                {
                    index++;
                }
            }
        }
        catch (final Exception ignored)
        {
            // 数据未就绪时按 1 处理。
        }
        return 1;
    }

    /**
     * 聊天中的商队名：小屋被玩家重命名时取小屋名称；否则按建立顺序编号“商队1/商队2…”。
     */
    private Component caravanDisplayNameComponent()
    {
        try
        {
            final String custom = building.getCustomName();
            if (custom != null && !custom.isBlank())
            {
                return Component.literal(custom);
            }
        }
        catch (final Throwable ignored)
        {
            // 名称获取失败时回退到编号。
        }
        return Component.translatable("com.caravan.name.numbered", caravanIndex());
    }

    /** 按 UUID 在殖民地市民中查找市民数据（未找到返回 null）。 */
    private ICitizenData findCitizenByUUID(final UUID uuid)
    {
        try
        {
            for (final ICitizenData citizen : job.getColony().getCitizenManager().getCitizens())
            {
                if (citizen.getUUID().equals(uuid))
                {
                    return citizen;
                }
            }
        }
        catch (final Exception ignored)
        {
            // 殖民地数据未就绪时返回 null。
        }
        return null;
    }

    /**
     * 备货（机制更改）：对行程中每个订单的缺失物品发起不定量请求（1-XX）；
     * 备货阶段【不再拿取物品】——所有需求计算只统计商队小屋存储内的数量，
     * 直到出发冷却完成（或本次交易所有交易品均已备齐）且满足上午出发要求时，
     * 一次性从小屋提取全部交易品到领袖+成员物品栏（放不下的保留在小屋），
     * 再按真实物品栏计算可行交易并出发。
     */
    private IAIState prepareForTrip()
    {
        resetDepartStillWatch();
        // （玩家改动选择后，立即增删本行程要执行的订单）。
        resyncTripFromModule();
        // 新一轮备货（totalPrepareTicks 归零）时重置补给不足提示标记。
        if (totalPrepareTicks == 0)
        {
            supplyWarningSent = false;
        }
        if (job.getTrip().isEmpty())
        {
            prepareWait = 0;
            totalPrepareTicks = 0;
            final CaravanTradeModule prepareModule = building.getFirstModuleOccurance(CaravanTradeModule.class);
            if (prepareModule != null)
            {
                prepareModule.setTripActive(false);
            }
            return AIWorkerState.IDLE;
        }

        if (!canAccessHutStorage())
        {
            walkToBuilding();
            return CaravanState.PREPARE;
        }

        // 只要满足任意一个交易的最低要求，就直接出发，不再等待倒计时。
        dailyBestEffortCheck();

        // 判定；小屋有帐篷则移入领袖背包（满则腾位），否则检查/发起请求。
        checkTentAndPrepare();

        // （按物品聚合，弹性 1-XX，trackedRequests 防重）。
        // 绿宝石补缺交易的售出品请求永远不会创建，商队永远等不到货（日志表现为
        // “[8x1红砖][0x10绿宝石]”只请求红砖、不请求绿宝石交易的售出品）。
        requestAllMissing();
        cancelSatisfiedRequests();

        totalPrepareTicks += STATE_TICK;
        detectTicks += STATE_TICK;
        if (detectTicks >= 80)
        {
            detectTicks = 0;
            // 主动取消，避免残留请求占据请求系统并干扰快递员。
            cancelUnneededRequests();
            // （checkCompletedBroadcasts），不再依赖本 80 刻节拍。
        }

        final boolean hardCapReached = totalPrepareTicks >= MAX_PREPARE_TICKS;
        // （携带量为 0 时该项恒满足），且至少一项交易的售出品满足（小屋+背包）
        // 时才进入出发等待阶段（400 刻）。
        // 没有帐篷/食物/火把也绝不出发（硬上限只豁免“售出品不足”）。
        final boolean tentReady = targetTentCount() <= 0 || countTentsAvailable() >= targetTentCount();
        final boolean foodReady = targetFoodStacks() <= 0 || countFoodAvailable() >= targetFoodStacks() * 64;
        final boolean torchReady = targetTorchStacks() <= 0
            || countTorchesInCaravan() + countInHut(new ItemStack(Items.TORCH)) >= targetTorchStacks() * 64;
        final boolean tradeReady = anyTradeSatisfied();
        if (!tentReady || !foodReady || !torchReady || (!tradeReady && !hardCapReached))
        {
            // 备货完成（交易品就绪）但因消耗品不足无法出发：提示玩家一次。
            if (tradeReady && !supplyWarningSent)
            {
                supplyWarningSent = true;
                notifySupplyShortage();
            }
            updateLeaderStatus(CaravanStatus.WAITING_ITEMS);
            prepareWait = 0;
            wanderNearHut();
            return CaravanState.PREPARE;
        }

        // 硬上限到达但没有任何交易满足：清空请求，带着现有物品出发
        // （能完成的交易完成，不能的标记失败，绝不无限期等待）。
        if (hardCapReached)
        {
            cancelMissingRequests();
        }

        updateLeaderStatus(CaravanStatus.READY_TO_DEPART);
        prepareWait = Math.min(prepareWait + STATE_TICK, PREPARE_WAIT_TICKS);
        // 交易品在下午/夜间送达时保持【等待出发】，次日日出后再走。
        // 则立刻出发，无需等满 400 刻。
        final boolean allSatisfied = allTradeSatisfied();
        if ((prepareWait < PREPARE_WAIT_TICKS && !(allSatisfied && isDepartureTime())) || !isDepartureTime())
        {
            return CaravanState.PREPARE;
        }

        // 转商队成员物品栏，仍放不下的保留在小屋存储）。
        extractAllForTrip();
        // （仅统计领袖/成员背包；携带量为 0 的项跳过），
        // 防止“小屋有货但领袖未提取”时缺消耗品出发。
        final int missingTents = targetTentCount() - countTentsInCaravan();
        final int missingFood = targetFoodStacks() * 64 - countFoodInCaravan();
        final int missingTorches = targetTorchStacks() * 64 - countTorchesInCaravan();
        if (missingTents > 0 || missingFood > 0 || missingTorches > 0)
        {
            updateLeaderStatus(CaravanStatus.WAITING_ITEMS);
            prepareWait = 0;
            return CaravanState.PREPARE;
        }
        // （机制修改：取消出发时的耐久损耗；扎营时才实际扣除）。
        if (!tripTentDeducted)
        {
            tripTentDeducted = true;
            deductTentDurability(false);
        }
        // 等待结束：按领袖+成员物品栏真实售出品计算可行的交易并出发
        // （其余交易留在列表中，下次出行再试）。
        pruneTripToSatisfiable();
        if (job.getTrip().isEmpty())
        {
            prepareWait = 0;
            totalPrepareTicks = 0;
            final CaravanTradeModule pruneModule = building.getFirstModuleOccurance(CaravanTradeModule.class);
            if (pruneModule != null)
            {
                pruneModule.setTripActive(false);
            }
            return CaravanState.PREPARE;
        }
        prepareWait = 0;
        totalPrepareTicks = 0;
        return CaravanState.DEPART;
    }

    /**
     * 赶路：从当前位置选择“最近”的剩余目标。
     * <ul>
     *   <li>目标在殖民地内：走到工作方块 → TRADE（停留 80 刻后完成）；</li>
     *   <li>目标在殖民地外：走到离目标最近的殖民地边界点 → 消失（AWAY）。</li>
     * </ul>
     */
    private IAIState depart()
    {
        updateLeaderStatus(CaravanStatus.TRADING);
        job.setDisplayPhase(JobCaravanLeader.AwayPhase.OUTBOUND);
        // 不再仅限于 AWAY 模拟阶段）。
        if (guardsBlockMovement())
        {
            waitForGuardsIdle();
            return CaravanState.DEPART;
        }
        if (!job.hasPendingTripTrades())
        {
            return CaravanState.RETURN;
        }
        if (!hasAnyCaravanSpace())
        {
            return CaravanState.RETURN;
        }
        currentTrade = nearestTripTrade();
        if (currentTrade == null)
        {
            return CaravanState.RETURN;
        }

        final IColony colony = job.getColony();
        final BlockPos target = currentTrade.trade().villagePos();
        // 不再使用以殖民地为圆心的 100 格圆形。
        // 目标在殖民地内：不消失，走到工作方块旁完成交易。
        // 目标在殖民地外：从当前位置朝目标方向走到边界的可站立点后消失。
        final boolean inColony = colony.isCoordInColony(world, target);
        final BlockPos navTarget = inColony ? target : borderPointTowards(target);
        final boolean knownUnreachable = unreachableTargets.contains(navTarget);
        boolean arrived = knownUnreachable || walkToUnSafePos(navTarget);
        boolean remoteFallback = knownUnreachable;
        if (!arrived)
        {
            final boolean stallHandled = handleDepartStall(navTarget);
            final int distSq = (int) Math.min(Integer.MAX_VALUE, worker.blockPosition().distSqr(navTarget));
            if (!navTarget.equals(departWatchTarget))
            {
                departWatchTarget = navTarget;
                departWatchBestDistSq = distSq;
                departWatchNoProgressTicks = 0;
                departWatchNavFailTicks = 0;
                departWatchTotalTicks = 0;
            }
            else if (distSq < departWatchBestDistSq)
            {
                departWatchBestDistSq = distSq;
                departWatchNoProgressTicks = 0;
                departWatchNavFailTicks = 0;
            }
            else
            {
                departWatchNoProgressTicks += STATE_TICK;
            }
            if (navDoneWithoutDestination())
            {
                departWatchNavFailTicks += STATE_TICK;
            }
            departWatchTotalTicks += STATE_TICK;
            final int noProgressLimit = inColony ? DEPART_STUCK_TIMEOUT_TICKS : DEPART_BORDER_NO_PROGRESS_TICKS;
            final int navFailLimit = inColony ? DEPART_NAV_FAIL_TIMEOUT_TICKS : DEPART_BORDER_NAV_FAIL_TICKS;
            final boolean borderWalkTooLong = !inColony && departWatchTotalTicks >= DEPART_BORDER_MAX_WALK_TICKS;
            if (!stallHandled
                && (departWatchNoProgressTicks >= noProgressLimit
                    || departWatchNavFailTicks >= navFailLimit
                    || borderWalkTooLong))
            {
                unreachableTargets.add(navTarget);
                remoteFallback = true;
                arrived = true;
                CaravanMod.LOGGER.warn(
                    "Caravan: 目标 {} 判定不可达（距离约 {} 格，{} 刻无进展，寻路失败累计 {} 刻，本段步行 {} 刻），本趟行程改为{}",
                    navTarget.toShortString(), Math.round(Math.sqrt(distSq)),
                    departWatchNoProgressTicks, departWatchNavFailTicks, departWatchTotalTicks,
                    inColony ? "就地模拟交易" : "就地进入模拟行程");
                departWatchTarget = null;
                departWatchNoProgressTicks = 0;
                departWatchNavFailTicks = 0;
                departWatchTotalTicks = 0;
            }
        }
        else
        {
            departWatchTarget = null;
            departWatchNoProgressTicks = 0;
            departWatchNavFailTicks = 0;
            departWatchTotalTicks = 0;
        }
        probeDepartTick(navTarget, target,
            (inColony ? "IN_COLONY" : "BORDER") + (remoteFallback ? "_REMOTE" : ""), arrived);
        if (!arrived)
        {
            return CaravanState.DEPART;
        }
        if (inColony)
        {
            tradeWait = 0;
            return CaravanState.TRADE;
        }
        vanish();
        return CaravanState.AWAY;
    }

    /**
     * 已禁用/已完成的条目从行程中移除，新勾选的条目加入行程。
     */
    private void resyncTripFromModule()
    {
        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module == null)
        {
            return;
        }

        final List<Integer> tradeIndices = module.getCurrentTradeIndices();
        final Map<Integer, Integer> expectedCopies = new HashMap<>();
        for (final int index : tradeIndices)
        {
            expectedCopies.put(index, module.getCurrentTradeCopies(index));
        }
        final Map<Integer, Integer> current = new HashMap<>();
        final java.util.Iterator<TripTrade> iterator = job.getTrip().iterator();
        while (iterator.hasNext())
        {
            final TripTrade entry = iterator.next();
            if (entry.status() != TripStatus.PENDING)
            {
                continue; // 已结算的副本保留（日志显示）。
            }
            if (!expectedCopies.containsKey(entry.offerIndex()))
            {
                iterator.remove(); // 其它层级的待执行任务不再保留（修复残留任务）。
                continue;
            }
            final int seen = current.getOrDefault(entry.offerIndex(), 0);
            if (seen >= expectedCopies.get(entry.offerIndex()))
            {
                iterator.remove(); // 超出当前层级副本数。
                continue;
            }
            current.put(entry.offerIndex(), seen + 1);
        }
        if (tradeIndices.isEmpty())
        {
            return;
        }
        for (final int currentTrade : tradeIndices)
        {
            final TradeOfferData offer = module.getOffer(currentTrade);
            final BlockPos target = module.getOfferWorkstation(currentTrade);
            if (offer == null || target == null)
            {
                continue;
            }
            final int existingCopies = current.getOrDefault(currentTrade, 0);
            for (int copy = existingCopies; copy < expectedCopies.get(currentTrade); copy++)
            {
                final VillagerTradeEntry villager = module.getVillagerForOffer(currentTrade);
                job.getTrip().add(new TripTrade(
                    villager != null ? villager.villagerId() : null,
                    currentTrade,
                    new com.example.caravan.item.TradeRecord(target, new ArrayList<>(offer.costs()), offer.result()),
                    TripStatus.PENDING));
            }
        }
    }

    /**
     * 遍历小屋的全部打开请求（不分市民），按请求物品匹配缺失项后逐个取消。
     */
    private void cancelMissingRequests()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (manager == null)
        {
            return;
        }
        // 修复：取消请求会修改“打开请求”集合，必须先复制再迭代，
        // 否则 ConcurrentModificationException 会导致取消不完整。
        try
        {
            for (final Collection<IToken<?>> tokens :
                new ArrayList<>(building.getOpenRequestsByRequestableType().values()))
            {
                for (final IToken<?> token : new ArrayList<>(tokens))
                {
                    cancelIfMissing(manager, token);
                }
            }
        }
        catch (final Exception ignored)
        {
            // 遍历异常不影响整体流程。
        }
        // 异步请求兜底。
        for (final IToken<?> token : job.getAsyncRequests())
        {
            cancelIfMissing(manager, token);
        }
    }

    /** 单个请求的异常安全取消（过期/已完成的请求直接忽略）。 */
    private void cancelIfMissing(final IRequestManager manager, final IToken<?> token)
    {
        try
        {
            final IRequest<?> request = manager.getRequestForToken(token);
            // 以 trackedRequests 记录为准（本 AI 通过 requestElastic 创建的 Stack 请求）。
            // 旧实现误取消两类请求导致卡死：
            // 1) Delivery/Pickup 等交付请求（货物在领袖背包中必然缺失）；
            // 2) 请求链的售出物子请求（S 节点，Stack 类型）——当领袖物品栏内已有
            //    部分售出品（即使数量不够）时，S 请求被当作“缺失”取消，
            //    运送请求被清掉，不再补充售出品到足量，请求流卡死。
            if (request == null
                || !(request.getRequest() instanceof com.minecolonies.api.colony.requestsystem.requestable.Stack))
            {
                return;
            }
            if (!trackedRequests.containsValue(token))
            {
                return; // 非本 AI 创建的请求（如模块请求链的 S 节点）不取消。
            }
            if (request.getRequest() instanceof IDeliverable deliverable
                && isMissing(deliverable.getResult()))
            {
                trackedRequests.remove(deliverable.getResult().getItem());
                manager.updateRequestState(token, RequestState.CANCELLED);
            }
        }
        catch (final Exception ignored)
        {
            // ignore
        }
    }

    private void cancelSatisfiedRequests()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (manager == null)
        {
            return;
        }
        for (final Map.Entry<Item, IToken<?>> entry : new ArrayList<>(trackedRequests.entrySet()))
        {
            final Item item = entry.getKey();
            final IToken<?> token = entry.getValue();
            final ItemStack probe = new ItemStack(item);
            if (countInHut(probe) + countInInventory(probe) >= totalNeededFor(probe))
            {
                trackedRequests.remove(item);
                try
                {
                    final IRequest<?> request = manager.getRequestForToken(token);
                    if (request != null && isOpenRequest(manager, token))
                    {
                        manager.updateRequestState(token, RequestState.CANCELLED);
                    }
                }
                catch (final Exception ignored)
                {
                    // 忽略过期令牌。
                }
            }
        }
    }

    private int totalNeededForItem(final Item item)
    {
        return totalNeededFor(new ItemStack(item));
    }

    private boolean isDepartureTime()
    {
        final long dayTime = world.getDayTime() % 24000L;
        return dayTime >= 1000L && dayTime < 6000L;
    }

    /** 该物品是否仍然缺失（小屋存储 + 领袖/成员物品栏）。 */
    private boolean isMissing(final ItemStack cost)
    {
        return countInHut(cost) + countInInventory(cost) < cost.getCount();
    }

    /**
     * 物品栏是否已满足至少一项（未完成）交易。
     * 使用“可执行”判定（备货阶段以小屋存储为准，出发后以物品栏为准）。
     */
    private boolean anyTradeSatisfied()
    {
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            if (isTradeSatisfiable(offer))
            {
                return true;
            }
        }
        return false;
    }

    private boolean allTradeSatisfied()
    {
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            if (!isTradeSatisfiable(offer))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * 检测同时统计【商队小屋存储 + 领袖/成员物品栏】内的数量；
     * 满足后进入出发等待，等待期间每殖民地刻按差额从小屋提取。
     */
    private boolean isTradeSatisfiable(final TripTrade offer)
    {
        for (final ItemStack cost : offer.trade().costs())
        {
            if (countInHut(cost) + countInInventory(cost) >= cost.getCount())
            {
                continue;
            }
            return false;
        }
        return true;
    }

    /**
     * 取消其已创建的售出品请求，避免请求残留并干扰快递员任务队列。
     */
    private void cancelUnneededRequests()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (manager == null)
        {
            return;
        }
        for (final Map.Entry<Item, IToken<?>> entry : new ArrayList<>(trackedRequests.entrySet()))
        {
            final Item item = entry.getKey();
            final ItemStack probe = new ItemStack(item);
            if (totalNeededFor(probe) > 0)
            {
                continue; // 行程仍需要该物品。
            }
            final IToken<?> token = entry.getValue();
            trackedRequests.remove(item);
            try
            {
                final IRequest<?> request = manager.getRequestForToken(token);
                if (request != null && isOpenRequest(manager, token))
                {
                    manager.updateRequestState(token, RequestState.CANCELLED);
                }
            }
            catch (final Exception ignored)
            {
                // 令牌可能已失效。
            }
        }
    }

    /**
     * <ul>
     *   <li>按物品聚合本次行程所有未完成交易的缺额（同一物品跨多个交易/副本合并）；</li>
     *   <li>每个缺失物品直接通过请求管理器创建 1..缺额 的弹性请求（min=1），
     *       不受 checkIfRequestForItemExistOrCreate 的 min 抑制逻辑影响；</li>
     *   <li>请求挂在建筑（requester = 小屋）上，可被取消逻辑找到；已有打开请求则跳过。</li>
     * </ul>
     */
    private void requestAllMissing()
    {
        final IRequestManager manager = job.getColony().getRequestManager();
        if (manager == null)
        {
            return;
        }
        // 背包+小屋已有量得到总缺额——旧实现“每笔交易都减一次已有量”，
        // 多笔交易需要同一物品时缺额被严重低估（如 5 笔书架各需 9 绿宝石、已有 5，
        // 正确缺额 40，旧实现只算出 5×(9-5)=20），导致售出品请求数量不足。
        final Map<ItemStorage, Integer> totalDemand = new HashMap<>();
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            for (final ItemStack cost : offer.trade().costs())
            {
                totalDemand.merge(new ItemStorage(cost), cost.getCount(), Integer::sum);
            }
        }
        final List<ItemStack> missingItems = new ArrayList<>();
        final List<Integer> missingCounts = new ArrayList<>();
        for (final Map.Entry<ItemStorage, Integer> entry : totalDemand.entrySet())
        {
            final ItemStack cost = entry.getKey().getItemStack();
            final int deficit = entry.getValue() - countInHut(cost) - countInInventory(cost);
            if (deficit <= 0)
            {
                continue;
            }
            missingItems.add(cost);
            missingCounts.add(deficit);
        }
        for (int i = 0; i < missingItems.size(); i++)
        {
            requestElastic(manager, missingItems.get(i), missingCounts.get(i));
        }
    }

    /**
     * 弹性请求：1..totalMissing。
     * 只有该请求已结束（完成/取消/失败）后才允许重新创建，避免持续重复请求。
     */
    private void requestElastic(final IRequestManager manager, final ItemStack item, final int totalMissing)
    {
        final IToken<?> existing = trackedRequests.get(item.getItem());
        if (existing != null && isOpenRequest(manager, existing))
        {
            return;
        }
        trackedRequests.remove(item.getItem());
        // 商队不再自产递归；请求无人能完成时由模块把主请求下放。
        try
        {
            // 小屋已有 3，则请求 6-15 个（3+6=9 满足一次交易，3+15=18 满足全部交易）。
            final int singleCost = singleTradeCost(item);
            final int alreadyHave = countInHut(item) + countInInventory(item);
            final int minCount = Math.max(1, singleCost - alreadyHave);
            final int maxCount = Math.max(minCount, totalMissing);
            final IToken<?> token = manager.createAndAssignRequest(building.getRequester(),
                new com.minecolonies.api.colony.requestsystem.requestable.Stack(item.copyWithCount(1), maxCount, minCount));
            trackedRequests.put(item.getItem(), token);
        }
        catch (final Exception ignored)
        {
            // 请求失败不阻塞备货流程。
        }
    }

    private int singleTradeCost(final ItemStack item)
    {
        int min = Integer.MAX_VALUE;
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            for (final ItemStack cost : offer.trade().costs())
            {
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(cost, item))
                {
                    min = Math.min(min, cost.getCount());
                }
            }
        }
        return min == Integer.MAX_VALUE ? 1 : min;
    }

    /** 小屋存储中该物品的数量（取货机制确认用）。 */
    private int countInHut(final ItemStack cost)
    {
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return 0;
        }
        int count = 0;
        for (int slot = 0; slot < hut.getSlots(); slot++)
        {
            final ItemStack stack = hut.getStackInSlot(slot);
            if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, cost))
            {
                count += stack.getCount();
            }
        }
        return count;
    }

    /** 该请求令牌对应的请求是否仍在进行中（未结束）。 */
    private static boolean isOpenRequest(final IRequestManager manager, final IToken<?> token)
    {
        try
        {
            final IRequest<?> request = manager.getRequestForToken(token);
            if (request == null)
            {
                return false;
            }
            final RequestState state = request.getState();
            return state != RequestState.COMPLETED
                && state != RequestState.CANCELLED
                && state != RequestState.OVERRULED
                && state != RequestState.FAILED;
        }
        catch (final Exception ignored)
        {
            return false;
        }
    }

    /**
     * 只有“所有将进行的交易售出品均已齐备”时才跳过等待直接出发；
     * 仅部分售出品送达时保持正常 400 刻等待倒计时（任意一项满足 → 进入等待；
     * 等待期间全部满足 → 立即出发；否则等待结束出发，且需满足上午时间限制）。
     */
    private void dailyBestEffortCheck()
    {
        final long day = world.getGameTime() / 24000L;
        if (day == lastDailyCheckDay)
        {
            return;
        }
        lastDailyCheckDay = day;
        if (isDepartureTime() && allTradeSatisfied())
        {
            cancelMissingRequests();
            prepareWait = PREPARE_WAIT_TICKS;
        }
    }

    private int totalNeededFor(final ItemStack cost)
    {
        int total = 0;
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            for (final ItemStack candidate : offer.trade().costs())
            {
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(candidate, cost))
                {
                    total += candidate.getCount();
                }
            }
        }
        return total;
    }

    /**
     * 更新商队领袖的日志状态；状态变化时把建筑标记为脏，
     * 使【日志】选项卡能较快收到同步（打开 GUI 时另有强制刷新消息）。
     */
    private void updateLeaderStatus(final CaravanStatus status)
    {
        if (job.getStatus() != status)
        {
            job.setStatus(status);
            building.markDirty();
        }
    }

    /**
     * 在目标工作方块旁停留 80 游戏刻后完成当前交易，然后继续下一个目标。
     */
    private IAIState tradeAtWorkstation()
    {
        resetDepartStillWatch();
        job.setDisplayPhase(JobCaravanLeader.AwayPhase.TRADING);
        if (currentTrade == null)
        {
            return CaravanState.DEPART;
        }
        if (tradeWait == 0)
        {
            CaravanMod.LOGGER.info(
                "CaravanProbe: trade.start offer={} target={} pos={} distSq={}",
                currentTrade.offerIndex(), currentTrade.trade().villagePos().toShortString(),
                worker.blockPosition().toShortString(),
                worker.blockPosition().distSqr(currentTrade.trade().villagePos()));
        }

        tradeWait += STATE_TICK;
        if (tradeWait < tradeDelayTicks())
        {
            return CaravanState.TRADE;
        }

        CaravanMod.LOGGER.info(
            "CaravanProbe: trade.done offer={} target={} pos={} waitTicks={}",
            currentTrade.offerIndex(), currentTrade.trade().villagePos().toShortString(),
            worker.blockPosition().toShortString(), tradeWait);
        probeDepartBranch = "";
        probeDepartNavTarget = null;
        probeDepartTradeTarget = null;
        completeTrade(currentTrade);
        currentTrade = null;
        return CaravanState.DEPART;
    }

    private int tradeDelayTicks()
    {
        return job.tradeDelayTicks();
    }

    /**
     * 确认并完成一笔交易：
     * 背包持有对应交易品 → 支付成本、生成成果并标记【已完成】；
     * 背包缺失交易品 → 不进行交易，标记【失败】。
     * 修复：该交易的全部副本均已结算（无论成功或失败）时，【单次】转为【禁用】，
     * 保证商队领袖归来后单次交易不再残留为“单次”状态。
     */
    private void completeTrade(final TripTrade offer)
    {
        boolean hasAllCosts = true;
        for (final ItemStack cost : offer.trade().costs())
        {
            if (!hasInInventory(cost))
            {
                hasAllCosts = false;
                break;
            }
        }
        if (hasAllCosts)
        {
            payCosts(offer.trade().costs());
            trackTradeStats(offer);
            if (!offer.trade().result().isEmpty())
            {
                final ItemStack result = offer.trade().result().copy();
                job.getResults().add(result);
                // 消失期间只记录成果，归来时由 restoreSuppliesAndResults 统一放入背包，
                // 避免重复入包。
                if (!job.isAway())
                {
                    ItemStack remaining = insertIntoInventory(worker.getInventoryCitizen(), result);
                    for (final AbstractEntityCitizen member : caravanMembers())
                    {
                        if (remaining.isEmpty())
                        {
                            break;
                        }
                        remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
                    }
                }
            }
        }
        // 先标记本笔状态，再判断是否已全部结算。
        job.markTripStatus(offer, hasAllCosts ? TripStatus.COMPLETED : TripStatus.FAILED);

        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module != null)
        {
            // 仅当该订单的全部副本均已结算（成功或失败）时，才把模块标记为完成：
            // 【单次】转禁用、【重复】保持；数量大于 1 时全部副本结算后才禁用。
            final boolean allCopiesSettled = job.getTrip().stream()
                .noneMatch(o -> o.offerIndex() == offer.offerIndex() && o.status() == TripStatus.PENDING);
            if (allCopiesSettled)
            {
                module.markCompleted(offer.offerIndex());
            }
            if (hasAllCosts)
            {
                grantVillagerXp(module, offer);
            }
        }
    }

    /**
     * 使用 StatsUtil.trackStatByStack：统计键格式为 "类别;物品名"，
     * 统计窗口会把它渲染为“类别翻译 + 数量 + 物品名翻译”。
     */
    private void trackTradeStats(final TripTrade offer)
    {
        for (final ItemStack cost : offer.trade().costs())
        {
            StatsUtil.trackStatByStack(building, "caravan_sold", cost, cost.getCount());
        }
        if (!offer.trade().result().isEmpty())
        {
            StatsUtil.trackStatByStack(building, "caravan_received", offer.trade().result(), offer.trade().result().getCount());
        }
    }

    /**
     * <ul>
     *   <li>村民实体已加载：立即应用经验/升级，并按原版交易池生成新等级的交易，
     *       随后重新记录到小屋 → GUI 显示新增交易；</li>
     *   <li>村民未加载：把经验累计到记录（pendingXp），待村民加载后由
     *       CaravanTradeModule.onColonyTick 统一补升级、补交易并刷新 GUI。</li>
     * </ul>
     */
    private void grantVillagerXp(final CaravanTradeModule module, final TripTrade offer)
    {
        // 不再依赖模块索引解析（避免重录后索引偏移导致经验发放到错误村民）。
        if (offer.villagerId() == null)
        {
            return;
        }
        final TradeOfferData offerData = module.getOffer(offer.offerIndex());
        final int xp = offerData != null ? offerData.xp() : 5;

        final Entity entity = world.getEntity(offer.villagerId());
        if (entity instanceof Villager villager)
        {
            CaravanTradeModule.applyXpToLoadedVillager(villager, xp);
            module.addVillagerTrades(villager, world);
        }
        else
        {
            module.addXpToVillager(offer.villagerId(), xp);
        }
    }

    /** 计算某物品在商队领袖背包中的数量。 */
    private int countInInventory(final ItemStack cost)
    {
        int count = 0;
        // 后置交易可直接消耗前置交易产出的物品。
        if (job.isAway())
        {
            for (final ItemStack result : job.getResults())
            {
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(result, cost))
                {
                    count += result.getCount();
                }
            }
        }
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                final ItemStack stack = inventory.getStackInSlot(slot);
                if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, cost))
                {
                    count += stack.getCount();
                }
            }
        }
        return count;
    }

    private List<InventoryCitizen> allCaravanInventories()
    {
        final List<InventoryCitizen> inventories = new ArrayList<>();
        inventories.add(worker.getInventoryCitizen());
        for (final AbstractEntityCitizen member : caravanMembers())
        {
            inventories.add(member.getInventoryCitizen());
        }
        return inventories;
    }

    private List<AbstractEntityCitizen> caravanMembers()
    {
        final List<AbstractEntityCitizen> members = new ArrayList<>();
        for (final WorkerBuildingModule module : building.getModulesByType(WorkerBuildingModule.class))
        {
            if (!module.getJobEntry().getKey().equals(CaravanMod.JOB_CARAVAN_MEMBER.getKey()))
            {
                continue;
            }
            for (final ICitizenData data : module.getAssignedCitizen())
            {
                if (data.getCitizenDiseaseHandler().isSick())
                {
                    continue;
                }
                data.getEntity().ifPresent(members::add);
            }
        }
        return members;
    }

    private boolean hasAnyCaravanSpace()
    {
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            if (inventory.hasSpace())
            {
                return true;
            }
        }
        return false;
    }

    private boolean hasInInventory(final ItemStack cost)
    {
        return countInInventory(cost) >= cost.getCount();
    }

    /**
     * 领袖背包放不下的物品转入商队成员物品栏；仍放不下的保留在小屋存储。
     * 提取完成后由 pruneTripToSatisfiable 按真实物品栏计算可行的交易。
     */
    private void extractAllForTrip()
    {
        // 只有在小屋方块附近才允许从小屋存储中取物。
        if (!canAccessHutStorage())
        {
            return;
        }
        // 与交易品一样要求先到达小屋方块附近。
        extractTentsFromHut();
        final IItemHandler hut = building.getItemHandlerCap((Direction) null);
        if (hut == null)
        {
            return;
        }
        final Map<com.minecolonies.api.crafting.ItemStorage, Integer> totalDemand = new HashMap<>();
        for (final TripTrade offer : job.getTrip())
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            for (final ItemStack cost : offer.trade().costs())
            {
                totalDemand.merge(new com.minecolonies.api.crafting.ItemStorage(cost), cost.getCount(), Integer::sum);
            }
        }
        for (final Map.Entry<com.minecolonies.api.crafting.ItemStorage, Integer> entry : totalDemand.entrySet())
        {
            final ItemStack cost = entry.getKey().getItemStack();
            int needed = entry.getValue() - countInInventory(cost);
            if (needed <= 0)
            {
                continue;
            }
            for (int slot = 0; slot < hut.getSlots() && needed > 0; slot++)
            {
                final ItemStack stack = hut.getStackInSlot(slot);
                if (!ItemStackUtils.compareItemStacksIgnoreStackSize(stack, cost))
                {
                    continue;
                }
                final ItemStack extracted = hut.extractItem(slot, Math.min(needed, stack.getCount()), false);
                if (extracted.isEmpty())
                {
                    continue;
                }
                // 领袖背包放不下 → 商队成员物品栏（扩展物品栏）→ 仍放不下则留在小屋。
                ItemStack remaining = insertIntoInventory(worker.getInventoryCitizen(), extracted);
                for (final AbstractEntityCitizen member : caravanMembers())
                {
                    if (remaining.isEmpty())
                    {
                        break;
                    }
                    remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
                }
                needed -= extracted.getCount() - remaining.getCount();
            }
        }
    }

    /**
     * 按领袖+成员物品栏中的真实售出品数量计算每个交易可行的副本数：
     * 同一售出品被多笔交易共享时按行程顺序贪心分配（先到先得）；
     * 超出可行副本数的交易从本次行程移除。行程的【日志】与每个交易点的
     * 等待时间（交易数 × 每笔延迟）随之按真实可行的交易数量计算。
     */
    private void pruneTripToSatisfiable()
    {
        // 汇总领袖与全部商队成员物品栏中的可用售出品数量。
        final Map<com.minecolonies.api.crafting.ItemStorage, Integer> available = new HashMap<>();
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                final ItemStack stack = inventory.getStackInSlot(slot);
                if (!stack.isEmpty())
                {
                    available.merge(new com.minecolonies.api.crafting.ItemStorage(stack), stack.getCount(), Integer::sum);
                }
            }
        }
        // 按行程顺序贪心保留可支付的副本：支付后从可用量中扣除。
        final java.util.Iterator<TripTrade> iterator = job.getTrip().iterator();
        while (iterator.hasNext())
        {
            final TripTrade offer = iterator.next();
            boolean canPay = true;
            for (final ItemStack cost : offer.trade().costs())
            {
                final int have = available.getOrDefault(
                    new com.minecolonies.api.crafting.ItemStorage(cost), 0);
                if (have < cost.getCount())
                {
                    canPay = false;
                    break;
                }
            }
            if (!canPay)
            {
                iterator.remove(); // 真实物品栏不足 → 本次行程不执行该副本。
                continue;
            }
            for (final ItemStack cost : offer.trade().costs())
            {
                final com.minecolonies.api.crafting.ItemStorage key =
                    new com.minecolonies.api.crafting.ItemStorage(cost);
                available.put(key, available.get(key) - cost.getCount());
            }
        }
    }

    /** 该订单的产出物是否被行程中其它待执行订单用作交易品（决定目标选择优先级）。 */
    private boolean isProducerOrder(final TripTrade offer)
    {
        final ItemStack result = offer.trade().result();
        if (result.isEmpty())
        {
            return false;
        }
        return job.getTrip().stream()
            .filter(o -> o != offer && o.status() == TripStatus.PENDING)
            .anyMatch(o -> {
                for (final ItemStack cost : o.trade().costs())
                {
                    if (ItemStackUtils.compareItemStacksIgnoreStackSize(cost, result))
                    {
                        return true;
                    }
                }
                return false;
            });
    }

    /**
     * 进入消失状态（目标在殖民地外）：
     * <ul>
     *   <li>保存随身补给；</li>
     *   <li>记录“当前位置 → 最远剩余目标”的距离，作为去程/回程的初始值；</li>
     *   <li>市民隐形，等待去程 → 交易中 → 回程 的阶段模拟结束。</li>
     * </ul>
     */
    private void vanish()
    {
        worker.getNavigation().stop();

        // 之后每一段由 job.afterTradingSettled() 依次推进到下一个最近目标。
        final JobCaravanLeader.TripTrade nearest = nearestTripTrade();
        final int firstDistance = nearest != null
            ? (int) Math.round(Math.sqrt(Math.max(1.0,
                worker.blockPosition().distSqr(nearest.trade().villagePos()))))
            : 0;

        // 保存随身补给（防止消失期间实体被重置导致丢失）。
        job.getSupplies().clear();
        final InventoryCitizen inventory = worker.getInventoryCitizen();
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            final ItemStack stack = inventory.getStackInSlot(slot);
            if (!stack.isEmpty())
            {
                job.getSupplies().add(stack.copy());
            }
        }

        job.vanish(firstDistance, worker.blockPosition());
        worker.setInvisible(true);
        setSimulationInvulnerable(true);
        // 一并隐形——此前成员需自行寻路到消失点，路径受阻/进食/寻路失败时
        // 单个成员会掉队（且回归传送只处理已隐形成员，掉队者被跳过）。
        syncMembersTo(worker.blockPosition(), true);
    }

    /**
     *  防止 mob 在商队消失/模拟阶段攻击商队人员。 */
    private void setSimulationInvulnerable(final boolean invulnerable)
    {
        try
        {
            worker.setInvulnerable(invulnerable);
            if (worker instanceof com.minecolonies.api.entity.ai.combat.threat.IThreatTableEntity threat)
            {
                threat.getThreatTable().resetTable();
            }
            worker.setLastHurtByMob(null);
            worker.setTarget(null);
        }
        catch (final Exception ignored)
        {
            // 保护设置失败不影响逻辑。
        }
    }

    private void syncMembersTo(final BlockPos pos, final boolean invisible)
    {
        for (final AbstractEntityCitizen member : caravanMembers())
        {
            try
            {
                member.teleportTo(
                    pos.getX() + 0.5 + world.random.nextInt(3) - 1,
                    worker.blockPosition().getY(),
                    pos.getZ() + 0.5 + world.random.nextInt(3) - 1);
                member.getNavigation().stop();
                member.setInvisible(invisible);
                member.setInvulnerable(invisible);
                if (member instanceof com.minecolonies.api.entity.ai.combat.threat.IThreatTableEntity threat)
                {
                    threat.getThreatTable().resetTable();
                }
                member.setLastHurtByMob(null);
                member.setTarget(null);
            }
            catch (final Exception ignored)
            {
                // 单个成员同步失败不影响其余成员与领袖。
            }
        }
    }

    /**
     * 消失期间阶段流：去程 → 交易中 →（仍有剩余交易 ? 去程 : 回程）。
     * <ul>
     *   <li>去程：距离每 20 刻减 10 格；归零 → 进入【交易中】；</li>
     *   <li>交易中：停留 本段 100 格内可执行交易数 × 每笔延迟；结束时结算本段交易的
     *       成果与模拟经验；若仍有未完成交易，模拟前往下一个最近交易地点（新一段去程）；</li>
     *   <li>回程：距离每 20 刻减 10 格；归零 → 归来（现身、恢复补给与成果），进入 RETURN。</li>
     * </ul>
     */
    private IAIState stayAway()
    {
        resetDepartStillWatch();
        updateLeaderStatus(CaravanStatus.TRADING);
        // 丢失后商队领袖会被 minecolonies 睡眠机制在夜间接管（job AI 暂停，
        // 导致夜间不扎营、清晨才补 CAMP）。穿越殖民地（步行现身）期间除外。
        if (!job.isWalkingThroughColony() && !worker.isInvisible())
        {
            worker.setInvisible(true);
            setSimulationInvulnerable(true);
        }
        // 食物：商队人员饱食度不足时食用菜单选定的食物。
        feedCaravanFromSupplies();

        // 交易中阶段：不触发状态机——保持“交易中”，交易倒计时结束后
        // 再判断是否应当夜行/扎营/露宿（第 4 条）。
        if (job.getAwayPhase() == JobCaravanLeader.AwayPhase.TRADING)
        {
            job.setCampStatus(JobCaravanLeader.CampStatus.TRADING);
        }
        else
        {
            // 模拟状态机（第 1-3 条）：扎营/露宿 → 停止移动（不推进模拟）。
            final JobCaravanLeader.CampStatus status = decideCampStatus();
            if (status == JobCaravanLeader.CampStatus.CAMP
                || status == JobCaravanLeader.CampStatus.ROUGH)
            {
                worker.getNavigation().stop();
                return CaravanState.AWAY;
            }
        }

        // 期间冻结距离倒数；到达后再次消失并继续模拟。
        if (job.isWalkingThroughColony())
        {
            return walkThroughColony();
        }
        // 领袖 6 格范围内才继续移动（模拟旅行中的隐形卫兵不参与判定）。
        if (guardsBlockMovement())
        {
            worker.getNavigation().stop();
            return CaravanState.AWAY;
        }
        final JobCaravanLeader.AwayPhase before = job.getAwayPhase();
        if (job.tickAway())
        {
            // 而非旧的消失位置；随行的商队成员一并传送到该处。
            final BlockPos returnPos = job.getAwayReturnPos();
            job.reappear();
            if (returnPos != null)
            {
                worker.teleportTo(
                    returnPos.getX() + 0.5,
                    worker.blockPosition().getY(),
                    returnPos.getZ() + 0.5);
                worker.getNavigation().stop();
                // （不再只传送已隐形成员，掉队者也会被拉回）。
                syncMembersTo(returnPos, false);
            }
            // 回程结算/传送，由 RETURN 状态的第一次 tick 再解除。
            revealDelayTicks = STATE_TICK;
            restoreSuppliesAndResults();
            // “消失状态=false”，使旅行地图标记在出现瞬间就消失（而非到达小屋后）。
            building.markDirty();
            return CaravanState.RETURN;
        }
        final JobCaravanLeader.AwayPhase after = job.getAwayPhase();
        if (before == JobCaravanLeader.AwayPhase.OUTBOUND
            && after == JobCaravanLeader.AwayPhase.TRADING)
        {
            // 到达目标区域：进入“交易中”阶段（停留时间已在 job.tickAway 内计算）。
            job.setCampStatus(JobCaravanLeader.CampStatus.TRADING);
        }
        else if (before == JobCaravanLeader.AwayPhase.TRADING
            && after == JobCaravanLeader.AwayPhase.RETURNING)
        {
            // 交易结束：结算本段 100 格内交易的成果与模拟经验，
            // 再由 job.afterTradingSettled() 决定下一段去程或回程。
            settlePendingTrades();
            job.afterTradingSettled();
            // 交易倒计时结束后单独做一次状态检查（不等待下一殖民地刻）。
            decideCampStatus();
        }
        // 距离每 20 刻变化一次，标记建筑脏以便日志页签尽快同步。
        building.markDirty();
        return CaravanState.AWAY;
    }

    /**
     * 中途穿越殖民地：不再让领袖在入口 A 与出口 B 之间直接横穿殖民地。
     * 改为先在入口 A 现形并导航回商队小屋；到达小屋后由 RETURN→DEPART 重新
     * 从小屋出发，前往“小屋→下一个目标”连线上的固定边界点，避免在复杂殖民地
     * 中从一个任意入口寻路到另一个任意出口。
     */
    private IAIState walkThroughColony()
    {
        resetDepartStillWatch();
        final BlockPos entry = job.getAwayColonyEntry();
        final BlockPos entrySurface = entry != null ? standableSurfaceAt(entry.getX(), entry.getZ()) : null;
        final BlockPos appear = entrySurface != null ? entrySurface
            : (entry != null ? entry : worker.blockPosition());
        CaravanMod.LOGGER.info(
            "CaravanProbe: colonywalk entry={} exit={} appear={} pos={} awayPos={}",
            entry != null ? entry.toShortString() : "null",
            job.getAwayColonyExit() != null ? job.getAwayColonyExit().toShortString() : "null",
            appear.toShortString(), worker.blockPosition().toShortString(),
            job.getAwayPos() != null ? job.getAwayPos().toShortString() : "null");
        probeDepartBranch = "";
        probeDepartNavTarget = null;
        probeDepartTradeTarget = null;
        probeReturnActive = false;
        job.reappear(); // 离开 AWAY 模拟：away=false、显示阶段 RETURNING
        worker.teleportTo(appear.getX() + 0.5D, appear.getY(), appear.getZ() + 0.5D);
        worker.getNavigation().stop();
        worker.setInvisible(false);
        setSimulationInvulnerable(false);
        syncMembersTo(appear, false);
        // away=false 后 countInInventory 不再统计 job.results：先把交易成果放回背包，
        // 再清空 results，避免最终回小屋时重复入库。
        restoreSuppliesAndResults();
        job.getResults().clear();
        revealDelayTicks = 0;
        midTripHutDetour = true;
        building.markDirty();
        return CaravanState.RETURN;
    }

    /**
     * 仅保存随身补给并隐形，随后调用 job.finishColonyWalk() 续接去程倒数。
     */
    private void revanish()
    {
        worker.getNavigation().stop();
        job.getSupplies().clear();
        final InventoryCitizen inventory = worker.getInventoryCitizen();
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            final ItemStack stack = inventory.getStackInSlot(slot);
            if (!stack.isEmpty())
            {
                job.getSupplies().add(stack.copy());
            }
        }
        worker.setInvisible(true);
        setSimulationInvulnerable(true);
        syncMembersTo(worker.blockPosition(), true);
        job.finishColonyWalk();
    }

    /** 交易阶段结束：结算本段模拟位置 100 格内仍未结算的交易（成功者完成，缺货者标记失败）。 */
    private void settlePendingTrades()
    {
        final BlockPos stop = job.getAwayPos();
        final long radiusSq = (long) JobCaravanLeader.TRADE_PACK_RADIUS * JobCaravanLeader.TRADE_PACK_RADIUS;
        int settled = 0;
        for (final TripTrade offer : new ArrayList<>(job.getTrip()))
        {
            if (offer.status() != TripStatus.PENDING)
            {
                continue;
            }
            if (stop != null && offer.trade().villagePos().distSqr(stop) > radiusSq)
            {
                continue;
            }
            completeTrade(offer);
            settled++;
        }
        // （EntityAIWorkDeliveryman 每次送达动作结算 addExperience(1.5)）。
        // 商队每完成一笔交易，领袖与每名（健康）商队成员获得对应经验奖励，
        // 由 CaravanExperienceHandler 按自定义属性比例分配（敏捷100%/智力50%等）。
        if (settled > 0)
        {
            grantTradeExperience(settled);
        }
    }

    private boolean guardsBlockMovement()
    {
        try
        {
            final java.util.List<AbstractEntityCitizen> guards =
                CaravanGuardHelper.caravanGuardCitizens(job.getColony());
            boolean anyVisible = false;
            boolean anyCombat = false;
            for (final AbstractEntityCitizen guard : guards)
            {
                if (guard.isInvisible())
                {
                    continue; // 模拟旅行中（消失）不参与判定。
                }
                anyVisible = true;
                if (guardInCombat(guard))
                {
                    anyCombat = true;
                }
            }
            if (anyCombat)
            {
                guardsWereInCombat = true;
                return true;
            }
            if (guardsWereInCombat)
            {
                if (!anyVisible)
                {
                    guardsWereInCombat = false; // 无可见卫兵（死亡/解散）→ 继续。
                    return false;
                }
                for (final AbstractEntityCitizen guard : guards)
                {
                    if (!guard.isInvisible() && guard.distanceToSqr(worker) > 36)
                    {
                        return true; // 战斗结束，等待卫兵回到 6 格内。
                    }
                }
                guardsWereInCombat = false; // 全部归队 → 继续移动。
            }
            return false;
        }
        catch (final Exception ignored)
        {
            return false;
        }
    }

    /** 战斗判定：卫兵 AI 处于 ATTACKING（原版战斗状态机），或在最近 3 秒内
     *  攻击过/受到攻击（捕捉状态机切换间隙的短暂战斗，避免漏检）。
     *  注意：不能用“威胁表非空”判定——豁免名单怪物会被扫描加入威胁表但不战斗。 */
    private boolean guardInCombat(final AbstractEntityCitizen guard)
    {
        try
        {
            final com.minecolonies.api.entity.ai.ITickingStateAI guardAI = guard.getCitizenJobHandler().getWorkAI();
            if (guardAI != null
                && guardAI.getState() == com.minecolonies.api.entity.ai.combat.CombatAIStates.ATTACKING)
            {
                return true;
            }
            final long now = world.getGameTime();
            return (guard.getLastHurtMob() != null && now - guard.getLastHurtMobTimestamp() < 60)
                || (guard.getLastAttacker() != null && now - guard.getLastHurtByMobTimestamp() < 60);
        }
        catch (final Exception ignored)
        {
            return false;
        }
    }

    /**
     *  取消当前寻路目标，改为附近 3 格内的随机点，避免领袖继续沿旧目标移动。 */
    private void waitForGuardsIdle()
    {
        worker.getNavigation().stop();
        final BlockPos waitTarget = worker.blockPosition().offset(
            world.random.nextInt(7) - 3,
            0,
            world.random.nextInt(7) - 3);
        walkToUnSafePos(waitTarget);
    }

    private void grantTradeExperience(final int trades)
    {
        final double xp = 1.5D * trades;
        try
        {
            worker.getCitizenExperienceHandler().addExperience(xp);
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                member.getCitizenExperienceHandler().addExperience(xp);
            }
        }
        catch (final Exception ignored)
        {
            // 经验结算失败不影响交易流程。
        }
    }

    /**
     * 若消失期间背包被清空则恢复保存的补给，并把交易成果放入背包。
     * 补给整体倒回——那会让“本应消耗掉的交易品”在回程时重新回到物品栏。
     * 只有“背包为空且一笔交易都未结算”时才恢复补给（此时背包为空只可能是
     * 实体被重置导致，恢复补给才安全）。
     */
    private void restoreSuppliesAndResults()
    {
        final InventoryCitizen inventory = worker.getInventoryCitizen();

        boolean empty = true;
        for (int slot = 0; slot < inventory.getSlots(); slot++)
        {
            if (!inventory.getStackInSlot(slot).isEmpty())
            {
                empty = false;
                break;
            }
        }
        final boolean anyTradeSettled = job.getTrip().stream()
            .anyMatch(offer -> offer.status() != TripStatus.PENDING);
        if (empty && !anyTradeSettled)
        {
            for (final ItemStack supply : job.getSupplies())
            {
                insertIntoInventory(inventory, supply);
            }
        }
        for (final ItemStack result : job.getResults())
        {
            ItemStack remaining = insertIntoInventory(inventory, result);
            for (final AbstractEntityCitizen member : caravanMembers())
            {
                if (remaining.isEmpty())
                {
                    break;
                }
                remaining = insertIntoInventory(member.getInventoryCitizen(), remaining);
            }
        }
    }

    /**
     * 回归：回小屋并把交易成果放入小屋存储；若还有剩余订单且背包有空间，
     * 继续下一轮出行；否则结束本次行程回到待机。
     */
    private IAIState returnFromTrip()
    {
        resetDepartStillWatch();
        updateLeaderStatus(CaravanStatus.TRADING);
        if (revealDelayTicks > 0)
        {
            revealDelayTicks -= STATE_TICK;
            if (revealDelayTicks <= 0)
            {
                worker.setInvisible(false);
                setSimulationInvulnerable(false);
            }
        }
        job.setDisplayPhase(JobCaravanLeader.AwayPhase.RETURNING);
        if (guardsBlockMovement())
        {
            waitForGuardsIdle();
            probeReturnTick(false);
            return CaravanState.RETURN;
        }
        final boolean arrived = walkToBuilding();
        probeReturnTick(arrived);
        if (!arrived)
        {
            return CaravanState.RETURN;
        }
        if (midTripHutDetour)
        {
            midTripHutDetour = false;
            if (job.hasPendingTripTrades() && hasAnyCaravanSpace())
            {
                return CaravanState.DEPART;
            }
            // 没有剩余可执行交易时，继续走正常回收入库流程。
        }

        // （参考快递员在仓库卸货：逐槽转移，放不下的保留原处），
        dumpAllCaravanInventoriesIntoHut();
        final int sickCount = settleNightIllness();
        sendTripSummary(sickCount);
        job.getResults().clear();
        final CaravanTradeModule tradeModule = building.getFirstModuleOccurance(CaravanTradeModule.class);
        // 商队保底计划仍待交付时，原生 Delivery followup 需要从商队小屋取走成果；
        // 此时不要额外创建把货物收进仓库的 pickup 请求。
        if (tradeModule == null || !tradeModule.hasPendingOnDemandRequests())
        {
            requestHutPickup();
        }

        if (job.hasPendingTripTrades() && hasAnyCaravanSpace())
        {
            return CaravanState.DEPART;
        }
        job.finishTrip();
        resetDepartWatch();
        final CaravanTradeModule finishModule = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (finishModule != null)
        {
            finishModule.setTripActive(false);
        }
        return AIWorkerState.IDLE;
    }

    /**
     * 让快递员来小屋取货（把成果送进仓库/殖民地）。
     *
     * <p>MineColonies 在 1.1.1285 之后修改了该 API：旧签名为
     * {@code createPickupRequest(int priority)}，新签名为
     * {@code createPickupRequest(int qty, boolean force)}（以 {@code force=true}
     * 达到旧的“使用最高建筑优先级”语义）。这里按运行时实际存在的重载调用，
     * 使本模组同时兼容 1.1.1285 与 1.1.1403+，避免 {@link NoSuchMethodError}
     * （它是 {@link Error} 而非 {@link Exception}，不会被普通 try/catch 拦住，
     * 会直接打死 AI tick 与服务端线程）。</p>
     */
    private void requestHutPickup()
    {
        try
        {
            final Class<?> buildingClass = building.getClass();
            final java.lang.reflect.Method twoArg =
                lookupMethod(buildingClass, "createPickupRequest", int.class, boolean.class);
            if (twoArg != null)
            {
                // 新版：qty=1 触发取货，force=true → getMaxBuildingPriority(true)，
                // 与旧版“用最高建筑优先级”的用法等价。
                twoArg.invoke(building, 1, Boolean.TRUE);
                return;
            }
            final java.lang.reflect.Method oneArg =
                lookupMethod(buildingClass, "createPickupRequest", int.class);
            if (oneArg != null)
            {
                // 旧版（≤1.1.1285）：参数即优先级。
                oneArg.invoke(building,
                    com.minecolonies.api.colony.requestsystem.requestable.deliveryman.AbstractDeliverymanRequestable
                        .getMaxBuildingPriority(false));
                return;
            }
            CaravanMod.LOGGER.debug("Caravan: 未找到 createPickupRequest，跳过取货请求");
        }
        catch (final Throwable ignored)
        {
            // 取货请求失败不阻塞回归流程（如无快递员/仓库等）。
        }
    }

    /** 沿继承链查找方法（方法可能是从父类继承的，与 MineColonies 版本的继承层级无关）。 */
    private static java.lang.reflect.Method lookupMethod(
        final Class<?> type, final String name, final Class<?>... parameterTypes)
    {
        Class<?> current = type;
        while (current != null && current != Object.class)
        {
            try
            {
                final java.lang.reflect.Method method = current.getDeclaredMethod(name, parameterTypes);
                try
                {
                    method.setAccessible(true);
                }
                catch (final RuntimeException ignored)
                {
                    // 无法提升可访问性时按原样返回，由 invoke 抛出的异常统一处理。
                }
                return method;
            }
            catch (final NoSuchMethodException ignored)
            {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    /** 选择下一个订单目标：优先“背包齐备可立即交易”→ 其次“产出被其它订单消耗”的订单 → 最近。 */
    private TripTrade nearestTripTrade()
    {
        final List<TripTrade> pending = job.getTrip().stream()
            .filter(offer -> offer.status() == TripStatus.PENDING)
            .toList();
        if (pending.isEmpty())
        {
            return null;
        }
        final TripTrade satisfiable = pending.stream()
            .filter(this::hasAllCostsInInventory)
            .min(Comparator.comparingDouble(o -> worker.blockPosition().distSqr(o.trade().villagePos())))
            .orElse(null);
        if (satisfiable != null)
        {
            return satisfiable;
        }
        final TripTrade producer = pending.stream()
            .filter(this::isProducerOrder)
            .min(Comparator.comparingDouble(o -> worker.blockPosition().distSqr(o.trade().villagePos())))
            .orElse(null);
        return producer != null ? producer
            : pending.stream()
                .min(Comparator.comparingDouble(o -> worker.blockPosition().distSqr(o.trade().villagePos())))
                .orElse(null);
    }
    private boolean hasAllCostsInInventory(final TripTrade offer)
    {
        for (final ItemStack cost : offer.trade().costs())
        {
            if (!hasInInventory(cost))
            {
                return false;
            }
        }
        return true;
    }

    /** 寻路任务已结束且路径未到达目标（不可达/只找到部分路径）。 */
    private boolean navDoneWithoutDestination()
    {
        try
        {
            final var navigation = worker.getNavigation();
            if (!(navigation instanceof com.minecolonies.core.entity.pathfinding.navigation.MinecoloniesAdvancedPathNavigate nav))
            {
                return false;
            }
            final var result = nav.getPathResult();
            if (result == null)
            {
                return false;
            }
            return nav.isDone() && result.hasPath() && !result.isPathReachingDestination();
        }
        catch (final Throwable ignored)
        {
            return false;
        }
    }

    /** 新行程开始/结束或回到小屋时，清空本次行程的不可达目标缓存。 */
    private void resetDepartWatch()
    {
        unreachableTargets.clear();
        departWatchTarget = null;
        departWatchBestDistSq = 0;
        departWatchNoProgressTicks = 0;
        departWatchNavFailTicks = 0;
        departWatchTotalTicks = 0;
        resetDepartStillWatch();
    }

    private void resetDepartStillWatch()
    {
        departStillPos = null;
        departStillTarget = null;
        departStillSince = 0L;
        departStillRepathed = false;
    }

    /**
     * 去程原地停留处理：停留超过 3 秒先从当前位置重寻路；重寻路后目标不变
     * 再次停留超过 3 秒，则沿当前位置→目的地连线传送整个商队到 4-16 格内
     * 最近的合法可站立位置，并发出卡死提示。
     *
     * @return 本刻是否已经执行（或正处于）停留处理，避免旧的长时超时回退抢先触发。
     */
    private boolean handleDepartStall(final BlockPos navTarget)
    {
        try
        {
            final BlockPos current = worker.blockPosition();
            final long now = world.getGameTime();
            if (departStillSince == 0L || !navTarget.equals(departStillTarget)
                || !current.equals(departStillPos))
            {
                departStillPos = current;
                departStillTarget = navTarget;
                departStillSince = now;
                departStillRepathed = false;
                return false;
            }
            if (now - departStillSince < DEPART_STILL_TICKS)
            {
                return departStillRepathed;
            }
            if (!departStillRepathed)
            {
                final long stillTicks = now - departStillSince;
                forceRepathTo(navTarget);
                departStillRepathed = true;
                departStillSince = now;
                CaravanMod.LOGGER.info(
                    "CaravanProbe: depart.repath pos={} target={} stillTicks={}",
                    current.toShortString(), navTarget.toShortString(), stillTicks);
                return true;
            }
            final BlockPos destination = findTeleportSpotAlongLine(current, navTarget, 4, 16);
            if (destination != null)
            {
                teleportCaravanTo(destination);
                notifyCaravanStuck(current);
                departStillPos = destination;
                departStillRepathed = false;
                departStillSince = now;
                forceRepathTo(navTarget);
                CaravanMod.LOGGER.info(
                    "CaravanProbe: depart.teleport pos={} to={} target={} distance={}",
                    current.toShortString(), destination.toShortString(), navTarget.toShortString(),
                    Math.round(Math.sqrt(current.distSqr(destination))));
                return true;
            }
            departStillSince = now;
            CaravanMod.LOGGER.info(
                "CaravanProbe: depart.stuckNoSpot pos={} target={}",
                current.toShortString(), navTarget.toShortString());
            return false;
        }
        catch (final Throwable ignored)
        {
            return false;
        }
    }

    /** 强制停止并重新发起一次到目标的寻路。 */
    private void forceRepathTo(final BlockPos target)
    {
        try
        {
            final var navigation = worker.getNavigation();
            navigation.stop();
            if (navigation instanceof com.minecolonies.core.entity.pathfinding.navigation.MinecoloniesAdvancedPathNavigate nav)
            {
                nav.walkTo(target, 1.0D);
            }
            else
            {
                walkToUnSafePos(target);
            }
        }
        catch (final Throwable ignored)
        {
            // 寻路失败时继续由后续刻重试。
        }
    }

    /** 传送整个商队（领袖 + 所有商队成员）到指定脚部位置。 */
    private void teleportCaravanTo(final BlockPos pos)
    {
        try
        {
            worker.teleportTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
            worker.getNavigation().stop();
            syncMembersTo(pos, false);
        }
        catch (final Throwable ignored)
        {
            // 传送失败不打断流程。
        }
    }

    /** 卡死提示（灰色系统消息）：[商队名]于<位置>处卡死，你可能需要重新规划道路。 */
    private void notifyCaravanStuck(final BlockPos stuckPos)
    {
        try
        {
            final Component message = Component.translatable(
                    "com.caravan.chat.stuck", caravanDisplayNameComponent(), stuckPos.toShortString())
                .withStyle(ChatFormatting.GRAY);
            for (final var player : world.players())
            {
                player.sendSystemMessage(message);
            }
        }
        catch (final Throwable ignored)
        {
            // 提示失败不影响寻路处理。
        }
    }

    /**
     * 沿当前位置→目的地的水平连线，从近到远在 4-16 格内寻找最近的合法可站立位置。
     * 连线上没有合法列时，再在连线两侧最多 2 格内寻找。
     */
    private BlockPos findTeleportSpotAlongLine(
        final BlockPos from, final BlockPos to, final int minDistance, final int maxDistance)
    {
        try
        {
            final double dx = to.getX() - from.getX();
            final double dz = to.getZ() - from.getZ();
            final double length = Math.sqrt(dx * dx + dz * dz);
            if (length < minDistance)
            {
                return null;
            }
            final double nx = dx / length;
            final double nz = dz / length;
            final int limit = (int) Math.min(maxDistance, Math.floor(length));
            for (int distance = minDistance; distance <= limit; distance++)
            {
                final int x = (int) Math.round(from.getX() + nx * distance);
                final int z = (int) Math.round(from.getZ() + nz * distance);
                final BlockPos spot = findLegalStandingAt(x, z, from.getY());
                if (spot != null && isValidTeleportDistance(from, spot, minDistance, maxDistance))
                {
                    return spot;
                }
            }
            for (int distance = minDistance; distance <= limit; distance++)
            {
                final double cx = from.getX() + nx * distance;
                final double cz = from.getZ() + nz * distance;
                for (int lateral = 1; lateral <= 2; lateral++)
                {
                    for (int sign = -1; sign <= 1; sign += 2)
                    {
                        final int x = (int) Math.round(cx - nz * lateral * sign);
                        final int z = (int) Math.round(cz + nx * lateral * sign);
                        final BlockPos spot = findLegalStandingAt(x, z, from.getY());
                        if (spot != null && isValidTeleportDistance(from, spot, minDistance, maxDistance))
                        {
                            return spot;
                        }
                    }
                }
            }
        }
        catch (final Throwable ignored)
        {
            // 找不到位置时由旧回退逻辑处理。
        }
        return null;
    }

    private static boolean isValidTeleportDistance(
        final BlockPos from, final BlockPos spot, final int minDistance, final int maxDistance)
    {
        final double distSq = from.distSqr(spot);
        return distSq >= (double) minDistance * minDistance && distSq <= (double) maxDistance * maxDistance;
    }

    /**
     * 在 (x,z) 列上寻找合法脚部位置：优先当前高度附近 ±4 格，其次该列高度图顶面
     * （要求与当前高度差不超过 8 格）。
     */
    private BlockPos findLegalStandingAt(final int x, final int z, final int preferredY)
    {
        for (int dy = 0; dy <= 4; dy++)
        {
            if (isLegalStandingPos(x, preferredY + dy, z))
            {
                return new BlockPos(x, preferredY + dy, z);
            }
            if (dy > 0 && isLegalStandingPos(x, preferredY - dy, z))
            {
                return new BlockPos(x, preferredY - dy, z);
            }
        }
        final BlockPos surface = standableSurfaceAt(x, z);
        if (surface != null && Math.abs(surface.getY() - preferredY) <= 8)
        {
            return surface;
        }
        return null;
    }

    /** 脚部及头部无碰撞、非流体、下方有坚固支撑，且脚部/头部不是火焰。 */
    private boolean isLegalStandingPos(final int x, final int y, final int z)
    {
        if (y <= world.getMinBuildHeight() + 1 || y >= world.getMaxBuildHeight() - 1)
        {
            return false;
        }
        final BlockPos feet = new BlockPos(x, y, z);
        final BlockPos head = feet.above();
        final BlockPos below = feet.below();
        final BlockState belowState = world.getBlockState(below);
        final BlockState feetState = world.getBlockState(feet);
        final BlockState headState = world.getBlockState(head);
        if (belowState.isAir() || !belowState.isFaceSturdy(world, below, Direction.UP))
        {
            return false;
        }
        if (!belowState.getFluidState().isEmpty()
            || !feetState.getFluidState().isEmpty()
            || !headState.getFluidState().isEmpty())
        {
            return false;
        }
        if (!feetState.getCollisionShape(world, feet).isEmpty()
            || !headState.getCollisionShape(world, head).isEmpty())
        {
            return false;
        }
        return !feetState.is(Blocks.FIRE) && !feetState.is(Blocks.SOUL_FIRE)
            && !feetState.is(Blocks.MAGMA_BLOCK) && !headState.is(Blocks.FIRE)
            && !headState.is(Blocks.SOUL_FIRE);
    }

    /**
     * 1.0.9-probe：记录去程所选目标/分支、每 100 刻的位置与寻路状态。
     * 仅用于定位“去程走入死胡同”问题，不改变任何决策。
     */
    private void probeDepartTick(
        final BlockPos navTarget, final BlockPos tradeTarget, final String branch, final boolean arrived)
    {
        try
        {
            final BlockPos pos = worker.blockPosition();
            final int distSq = (int) Math.min(Integer.MAX_VALUE, pos.distSqr(navTarget));
            final boolean changed = !branch.equals(probeDepartBranch)
                || probeDepartNavTarget == null || !probeDepartNavTarget.equals(navTarget)
                || probeDepartTradeTarget == null || !probeDepartTradeTarget.equals(tradeTarget);
            if (changed)
            {
                probeDepartBranch = branch;
                probeDepartNavTarget = navTarget;
                probeDepartTradeTarget = tradeTarget;
                probeDepartTicks = 0;
                probeDepartHeartbeat = 0;
                probeDepartBestDistSq = distSq;
                probeDepartNoProgressTicks = 0;
                CaravanMod.LOGGER.info(
                    "CaravanProbe: depart.start branch={} tradeTarget={} navTarget={} targetBlock={} pos={} distSq={} pending={}",
                    branch, tradeTarget.toShortString(), navTarget.toShortString(),
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(world.getBlockState(tradeTarget).getBlock()),
                    pos.toShortString(), distSq,
                    job.getTrip().stream().filter(o -> o.status() == TripStatus.PENDING).count());
            }
            else
            {
                probeDepartTicks += STATE_TICK;
                if (distSq < probeDepartBestDistSq)
                {
                    probeDepartBestDistSq = distSq;
                    probeDepartNoProgressTicks = 0;
                }
                else
                {
                    probeDepartNoProgressTicks += STATE_TICK;
                }
                probeDepartHeartbeat += STATE_TICK;
            }
            if (arrived)
            {
                CaravanMod.LOGGER.info(
                    "CaravanProbe: depart.arrived branch={} navTarget={} tradeTarget={} pos={} distSq={} ticks={} nav={}",
                    branch, navTarget.toShortString(), tradeTarget.toShortString(), pos.toShortString(),
                    distSq, probeDepartTicks, probeNavState());
                probeDepartBranch = "";
                probeDepartNavTarget = null;
                probeDepartTradeTarget = null;
                probeReturnActive = false;
                return;
            }
            if (!changed && probeDepartHeartbeat < PROBE_HEARTBEAT_TICKS)
            {
                return;
            }
            probeDepartHeartbeat = 0;
            CaravanMod.LOGGER.info(
                "CaravanProbe: depart.tick branch={} tradeTarget={} navTarget={} pos={} distSq={} bestDistSq={} noProgressTicks={} departTicks={} nav={}",
                branch, tradeTarget.toShortString(), navTarget.toShortString(), pos.toShortString(), distSq,
                probeDepartBestDistSq, probeDepartNoProgressTicks, probeDepartTicks, probeNavState());
        }
        catch (final Throwable ignored)
        {
            // 探针不能影响 AI。
        }
    }

    /**
     * 1.0.9-probe：记录回程（walkToBuilding）的位置/距离/寻路状态，作为去程卡住的对照。
     */
    private void probeReturnTick(final boolean arrived)
    {
        try
        {
            final BlockPos pos = worker.blockPosition();
            final BlockPos hut = building.getPosition();
            final int distSq = (int) Math.min(Integer.MAX_VALUE, pos.distSqr(hut));
            if (!probeReturnActive)
            {
                probeReturnActive = true;
                probeReturnTicks = 0;
                probeReturnHeartbeat = 0;
                probeReturnBestDistSq = distSq;
                probeReturnNoProgressTicks = 0;
                probeDepartBranch = "";
                probeDepartNavTarget = null;
                probeDepartTradeTarget = null;
                CaravanMod.LOGGER.info(
                    "CaravanProbe: return.start pos={} hut={} distSq={} pending={} nav={}",
                    pos.toShortString(), hut.toShortString(), distSq,
                    job.getTrip().stream().filter(o -> o.status() == TripStatus.PENDING).count(), probeNavState());
            }
            else
            {
                probeReturnTicks += STATE_TICK;
                if (distSq < probeReturnBestDistSq)
                {
                    probeReturnBestDistSq = distSq;
                    probeReturnNoProgressTicks = 0;
                }
                else
                {
                    probeReturnNoProgressTicks += STATE_TICK;
                }
                probeReturnHeartbeat += STATE_TICK;
            }
            if (arrived)
            {
                CaravanMod.LOGGER.info(
                    "CaravanProbe: return.arrived pos={} hut={} distSq={} ticks={}",
                    pos.toShortString(), hut.toShortString(), distSq, probeReturnTicks);
                probeReturnActive = false;
                return;
            }
            if (probeReturnHeartbeat >= PROBE_HEARTBEAT_TICKS)
            {
                probeReturnHeartbeat = 0;
                CaravanMod.LOGGER.info(
                    "CaravanProbe: return.tick pos={} hut={} distSq={} bestDistSq={} noProgressTicks={} returnTicks={} nav={}",
                    pos.toShortString(), hut.toShortString(), distSq, probeReturnBestDistSq,
                    probeReturnNoProgressTicks, probeReturnTicks, probeNavState());
            }
        }
        catch (final Throwable ignored)
        {
            // 探针不能影响 AI。
        }
    }

    /** 1.0.9-probe：MineColonies 寻路状态摘要（是否有路、是否到达目标、当前路径长度与目标点）。 */
    private String probeNavState()
    {
        try
        {
            final var navigation = worker.getNavigation();
            if (!(navigation instanceof com.minecolonies.core.entity.pathfinding.navigation.MinecoloniesAdvancedPathNavigate nav))
            {
                return "done=" + navigation.isDone() + " type=" + navigation.getClass().getSimpleName();
            }
            final var result = nav.getPathResult();
            if (result == null)
            {
                return "done=" + nav.isDone() + " followTicks=" + nav.getTicksSinceStartPathFollow() + " result=null";
            }
            final StringBuilder info = new StringBuilder();
            info.append("done=").append(nav.isDone())
                .append(" followTicks=").append(nav.getTicksSinceStartPathFollow())
                .append(" hasPath=").append(result.hasPath())
                .append(" reachesDest=").append(result.isPathReachingDestination())
                .append(" failedDest=").append(result.failedToReachDestination());
            try
            {
                if (result.hasPath())
                {
                    info.append(" pathLen=").append(result.getPathLength());
                }
            }
            catch (final Throwable ignored)
            {
            }
            try
            {
                if (result.getJob() instanceof com.minecolonies.core.entity.pathfinding.pathjobs.PathJobMoveToLocation move)
                {
                    info.append(" pathDest=").append(move.getDestination().toShortString());
                }
            }
            catch (final Throwable ignored)
            {
            }
            return info.toString();
        }
        catch (final Throwable ex)
        {
            return "navError=" + ex.getClass().getSimpleName();
        }
    }

    /**
     * 从商队小屋沿目标方向扫描，返回最后一个仍属于殖民地领地的位置，
     * 并把 Y 落到该列可站立的地表（必要时沿射线向殖民地内回退几格找可站立列）。
     *
     * <p>旧实现从殖民地中心出发，且 Y 使用领袖当前高度；在较大/不规则殖民地中，
     * 中心射线与“当前位置→目标”射线离开领地的位置可能相差几十格，边界地面也常比
     * 小屋低 10 格以上。walkToUnSafePos 的三维到达判定（≤4 格）因此永远不成立，
     * 领袖会一直滞留 DEPART。这里同时修正射线起点与 Y。</p>
     */
    private BlockPos borderPointTowards(final BlockPos target)
    {
        // 必须以固定的商队小屋为射线起点：若用每 tick 变化的 worker 位置，目标点会
        // 随领袖移动而漂移，导致每 tick 重算一个不同的边界点并在两点间来回走。
        final BlockPos origin = building.getPosition();
        final double dx = target.getX() - origin.getX();
        final double dz = target.getZ() - origin.getZ();
        final double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0)
        {
            return origin;
        }
        final double nx = dx / length;
        final double nz = dz / length;
        final IColony colony = job.getColony();
        BlockPos lastInside = origin;
        // 从当前位置以 1 格步长扫描，直到离开殖民地领地为止。
        for (double step = 1.0D; step <= length; step += 1.0D)
        {
            final BlockPos probe = new BlockPos(
                (int) Math.round(origin.getX() + nx * step),
                origin.getY(),
                (int) Math.round(origin.getZ() + nz * step));
            if (!colony.isCoordInColony(world, probe))
            {
                break;
            }
            lastInside = probe;
        }
        // 边界点可能在建筑、树冠或水面上：沿射线向殖民地内侧回退最多 32 格，
        // 找第一个可站立（上方两格无碰撞、下方有坚固支撑面、无流体）的列。
        final int maxBackoff = (int) Math.min(32.0D, length);
        for (int back = 0; back <= maxBackoff; back += 2)
        {
            final int px = lastInside.getX() - (int) Math.round(nx * back);
            final int pz = lastInside.getZ() - (int) Math.round(nz * back);
            if (!colony.isCoordInColony(world, new BlockPos(px, origin.getY(), pz)))
            {
                continue;
            }
            final BlockPos surface = standableSurfaceAt(px, pz);
            if (surface != null)
            {
                return surface;
            }
        }
        // 最后兜底：至少把 Y 放到该列地表高度，避免返回一个悬空目标。
        final int fallbackY = world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            lastInside.getX(), lastInside.getZ());
        return new BlockPos(lastInside.getX(), fallbackY, lastInside.getZ());
    }

    /**
     * 返回 (x,z) 列上最高的可站立脚部位置；找不到可站立列时返回 null。
     */
    private BlockPos standableSurfaceAt(final int x, final int z)
    {
        final int surfaceY = world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        final BlockPos feet = new BlockPos(x, surfaceY, z);
        final BlockPos below = feet.below();
        final BlockState belowState = world.getBlockState(below);
        final BlockState feetState = world.getBlockState(feet);
        final BlockState headState = world.getBlockState(feet.above());
        if (belowState.isAir() || !belowState.isFaceSturdy(world, below, Direction.UP))
        {
            return null;
        }
        if (!belowState.getFluidState().isEmpty()
            || !feetState.getFluidState().isEmpty()
            || !headState.getFluidState().isEmpty())
        {
            return null;
        }
        if (!feetState.getCollisionShape(world, feet).isEmpty()
            || !headState.getCollisionShape(world, feet.above()).isEmpty())
        {
            return null;
        }
        return feet;
    }

    /** 从背包扣除交易成本（模拟支付）。 */
    private void payCosts(final List<ItemStack> costs)
    {
        // 再扣实体背包；避免“已消耗的绿宝石在归来时重新回到背包”。
        if (job.isAway())
        {
            final List<ItemStack> results = job.getResults();
            for (final ItemStack cost : costs)
            {
                int remaining = cost.getCount();
                for (final java.util.Iterator<ItemStack> it = results.iterator(); it.hasNext() && remaining > 0;)
                {
                    final ItemStack stack = it.next();
                    if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, cost))
                    {
                        final int toTake = Math.min(remaining, stack.getCount());
                        stack.shrink(toTake);
                        remaining -= toTake;
                        if (stack.isEmpty())
                        {
                            it.remove();
                        }
                    }
                }
            }
        }
        final List<InventoryCitizen> inventories = allCaravanInventories();
        for (final ItemStack cost : costs)
        {
            int remaining = cost.getCount();
            for (final InventoryCitizen inventory : inventories)
            {
                for (int slot = 0; slot < inventory.getSlots() && remaining > 0; slot++)
                {
                    final ItemStack stack = inventory.getStackInSlot(slot);
                    if (ItemStackUtils.compareItemStacksIgnoreStackSize(stack, cost))
                    {
                        final int toTake = Math.min(remaining, stack.getCount());
                        stack.shrink(toTake);
                        remaining -= toTake;
                    }
                }
                inventory.markDirty();
            }
        }
    }

    /**
     * 参考 minecolonies 快递员在仓库卸货（逐槽 transferItemStackIntoNextFreeSlotInItemHandler），
     * 小屋放不下的物品保留在原物品栏（不丢失）。
     */
    private void dumpAllCaravanInventoriesIntoHut()
    {
        if (!canAccessHutStorage())
        {
            return;
        }
        final IItemHandler hutHandler = building.getItemHandlerCap((Direction) null);
        if (hutHandler == null)
        {
            return;
        }

        // 但【商队帐篷】保留在背包中（帐篷是出行装备，不应被当作交易成果卸下）。
        for (final InventoryCitizen inventory : allCaravanInventories())
        {
            final List<Integer> slots = new ArrayList<>();
            for (int slot = 0; slot < inventory.getSlots(); slot++)
            {
                final ItemStack stack = inventory.getStackInSlot(slot);
                if (!stack.isEmpty()
                    && stack.getItem() != com.example.caravan.CaravanMod.CARAVAN_TENT.get())
                {
                    slots.add(slot);
                }
            }
            // 从高槽位开始转移，避免低槽位索引失效。
            Collections.reverse(slots);
            for (final int slot : slots)
            {
                InventoryUtils.transferItemStackIntoNextFreeSlotInItemHandler(inventory, slot, hutHandler);
            }
            inventory.markDirty();
        }
    }

    /** 把物品放入指定物品栏，返回未能放下的剩余部分（空栈 = 全部放入）。 */
    private static ItemStack insertIntoInventory(final InventoryCitizen inventory, final ItemStack stack)
    {
        ItemStack remaining = stack.copy();
        for (int slot = 0; slot < inventory.getSlots() && !remaining.isEmpty(); slot++)
        {
            remaining = inventory.insertItem(slot, remaining, false);
        }
        return remaining;
    }
}

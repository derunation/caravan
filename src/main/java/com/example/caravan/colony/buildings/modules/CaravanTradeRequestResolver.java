package com.example.caravan.colony.buildings.modules;

import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.core.colony.requestsystem.resolvers.core.AbstractRequestResolver;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;

/**
 * 商队小屋的兜底 resolver。
 *
 * <p>它只在以下时机接手请求：原生工匠/仓库/重试解析方都已失败，请求真正下放到
 * {@code StandardPlayerRequestResolver}，且 {@link CaravanTradeModule} 已为该请求或
 * 其顶层可交付祖先建立了兜底计划。普通创建/分配流程中 {@link #canResolveRequest} 为
 * false，因此不会抢原生解析方的请求。</p>
 *
 * <p>接手后，请求由商队通过交易备货；备好后模块只对本 resolver 自己的请求调用
 * {@code updateRequestState(RESOLVED)}。随后 MineColonies 的
 * {@code RequestHandler.onRequestResolved} 调用本 resolver 的
 * {@link #getFollowupRequestForCompletion}，把标准 Delivery 挂为子请求并自动分配快递员。
 * 全部 Delivery COMPLETED 后，父请求由原生 {@code onRequestCompleted} 自动 COMPLETED，
 * 不再有私有 Delivery 映射、手动拆父子或强制完成其它解析方的请求。</p>
 */
public class CaravanTradeRequestResolver extends AbstractRequestResolver<IDeliverable>
{
    /**
     * 只对计划候选生效，因此可以高于原生解析方优先级；这样原生取消子链后的
     * reassignRequest 会优先选中本 resolver，而不会再次落回工匠解析方。
     */
    private static final int PRIORITY = 10000;

    public CaravanTradeRequestResolver(final ILocation location, final IToken<?> token)
    {
        super(location, token);
    }

    @Override
    public TypeToken<? extends IDeliverable> getRequestType()
    {
        return TypeToken.of(IDeliverable.class);
    }

    /** 通过本 resolver 的位置（商队小屋）查找交易模块。 */
    private CaravanTradeModule findModule(final IRequestManager manager)
    {
        try
        {
            final IColony colony = manager.getColony();
            final IBuilding building = colony.getServerBuildingManager()
                .getBuilding(getLocation().getInDimensionLocation(), BuildingCaravanLeader.class);
            if (building instanceof BuildingCaravanLeader caravan)
            {
                return caravan.getFirstModuleOccurance(CaravanTradeModule.class);
            }
        }
        catch (final Exception ignored)
        {
            // 殖民地数据未就绪。
        }
        return null;
    }

    @Override
    public boolean canResolveRequest(final IRequestManager manager, final IRequest<? extends IDeliverable> request)
    {
        if (!(request.getRequest() instanceof IDeliverable))
        {
            return false;
        }
        final CaravanTradeModule module = findModule(manager);
        final boolean candidate = module != null
            && (request.getRequest() instanceof CaravanTradeOrderRequestable
                || module.isCaravanCandidate(request.getId()));
        if (candidate)
        {
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: resolver.canResolve req={} item={} => true", request.getId(), request.getRequest());
        }
        return candidate;
    }

    @Override
    public List<IToken<?>> attemptResolveRequest(final IRequestManager manager, final IRequest<? extends IDeliverable> request)
    {
        final CaravanTradeModule module = findModule(manager);
        if (module == null)
        {
            return null;
        }
        if (request.getRequest() instanceof CaravanTradeOrderRequestable order)
        {
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: resolver.attempt tradeOrder req={} order={}", request.getId(), order);
            return module.createTradeCostChildren(manager, request, order, this);
        }
        if (!module.isCaravanCandidate(request.getId()))
        {
            return null;
        }
        // 主请求先创建一个原生“商队交易订单”子请求（用于 GUI 可视化和承载成本子链）。
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: resolver.attempt main req={} item={} => create trade tasks", request.getId(), request.getRequest());
        return module.createTradeTasksForPlan(manager, request, this);
    }

    @Override
    public void resolveRequest(final IRequestManager manager, final IRequest<? extends IDeliverable> request)
    {
        final CaravanTradeModule module = findModule(manager);
        if (module == null)
        {
            return;
        }
        if (request.getRequest() instanceof CaravanTradeOrderRequestable)
        {
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: resolver.resolve tradeOrder req={} state={} order={}",
                request.getId(), request.getState(), request.getRequest());
            module.onCaravanTradeCostsReady(manager, request);
        }
        else
        {
            com.example.caravan.CaravanMod.LOGGER.info(
                "CaravanProbe: resolver.resolve main req={} state={} item={}",
                request.getId(), request.getState(), request.getRequest());
            module.onCaravanMainReady(manager, request);
        }
    }

    /**
     * 请求到达 RESOLVED 时由 MineColonies 调用。返回的标准 Delivery 请求会被
     * RequestHandler 自动挂成该请求的子请求并分配快递员；快递员完成它们后父请求原生 COMPLETED。
     */
    @Override
    public List<IRequest<?>> getFollowupRequestForCompletion(
        final IRequestManager manager,
        final IRequest<? extends IDeliverable> completedRequest)
    {
        final CaravanTradeModule module = findModule(manager);
        if (module == null)
        {
            return null;
        }
        if (completedRequest.getRequest() instanceof CaravanTradeOrderRequestable)
        {
            // 交易订单完成代表交易已经执行；不产生自己的 Delivery，由主请求的成果交付链处理。
            return null;
        }
        return module.createDeliveryFollowups(manager, completedRequest, this);
    }

    @Override
    public void onAssignedRequestBeingCancelled(final IRequestManager manager, final IRequest<? extends IDeliverable> request)
    {
        if (request.getRequest() instanceof CaravanTradeOrderRequestable)
        {
            removeTradeTask(manager, request);
        }
        else
        {
            removePlan(manager, request.getId());
        }
    }

    @Override
    public void onAssignedRequestCancelled(final IRequestManager manager, final IRequest<? extends IDeliverable> request)
    {
        if (request.getRequest() instanceof CaravanTradeOrderRequestable)
        {
            removeTradeTask(manager, request);
        }
        else
        {
            removePlan(manager, request.getId());
        }
    }

    @Override
    public void onRequestedRequestComplete(final IRequestManager manager, final IRequest<?> request)
    {
        // 本 resolver 作为 requester 的请求是它创建的 Delivery followup；
        // 父请求的完成由 next colony tick 的 checkCaravanPlans 清理，不应在这里误删父计划。
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: resolver.requesterCallback complete req={} state={} class={}",
            request.getId(), request.getState(), request.getRequest().getClass().getSimpleName());
    }

    @Override
    public void onRequestedRequestCancelled(final IRequestManager manager, final IRequest<?> request)
    {
        // 取消 Delivery 时 MineColonies 的 onChildRequestCancelled 会 reassign 父请求，
        // 随后 onAssignedRequestBeingCancelled 会删除计划；若没有，则 next tick 会校验状态。
        com.example.caravan.CaravanMod.LOGGER.info(
            "CaravanProbe: resolver.requesterCallback cancelled req={} state={} class={}",
            request.getId(), request.getState(), request.getRequest().getClass().getSimpleName());
    }

    private void removePlan(final IRequestManager manager, final IToken<?> token)
    {
        final CaravanTradeModule module = findModule(manager);
        if (module != null)
        {
            module.removeCaravanPlan(token);
        }
    }

    private void removeTradeTask(final IRequestManager manager, final IRequest<?> request)
    {
        final CaravanTradeModule module = findModule(manager);
        if (module != null)
        {
            module.onCaravanTradeTaskUnassigned(manager, request);
        }
    }

    @Override
    public boolean isValid()
    {
        return true;
    }

    @Override
    public int getPriority()
    {
        return PRIORITY;
    }

    /** 请求树中“处理中”一栏显示“商队小屋”。 */
    @Override
    public MutableComponent getRequesterDisplayName(final IRequestManager manager, final IRequest<?> request)
    {
        return Component.translatable("com.caravan.gui.resolver_name");
    }
}

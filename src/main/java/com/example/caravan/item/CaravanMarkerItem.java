package com.example.caravan.item;

import com.example.caravan.CaravanMod;
import com.example.caravan.block.BlockHutCaravanLeader;
import com.example.caravan.colony.buildings.BuildingCaravanLeader;
import com.example.caravan.colony.buildings.modules.CaravanTradeModule;
import com.example.caravan.colony.buildings.modules.VillagerTradeEntry;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;

import java.util.List;

/**
 * Test item: right-click a vanilla villager to record its first trade together
 * with the nearest village centre (a bell, falling back to the villager itself).
 * Placing the marked item into the caravan hut's chest creates a trade order for
 * the Caravan Leader.
 */
public class CaravanMarkerItem extends Item
{
    private static final String TAG_BOUND_HUT = "bound_hut";

    public CaravanMarkerItem(final Properties properties)
    {
        super(properties);
    }

    /** Store the bound hut position in the marker's NBT. */
    public static void setBoundHut(final ItemStack stack, final BlockPos hutPos)
    {
        stack.getOrCreateTag().putIntArray(TAG_BOUND_HUT,
            new int[]{hutPos.getX(), hutPos.getY(), hutPos.getZ()});
    }

    /** Read the bound hut position from the marker's NBT, or null when unbound. */
    public static BlockPos getBoundHut(final ItemStack stack)
    {
        final CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(TAG_BOUND_HUT, Tag.TAG_INT_ARRAY))
        {
            return null;
        }
        final int[] pos = tag.getIntArray(TAG_BOUND_HUT);
        return pos.length == 3 ? new BlockPos(pos[0], pos[1], pos[2]) : null;
    }

    /**
     * Right-click a caravan hut to bind the marker to it. The bound hut receives
     * all villager trades recorded with the marker.
     */
    @Override
    public InteractionResult useOn(final UseOnContext context)
    {
        if (!context.getLevel().isClientSide
            && context.getLevel().getBlockState(context.getClickedPos()).getBlock() instanceof BlockHutCaravanLeader)
        {
            final BlockPos hutPos = context.getClickedPos();
            setBoundHut(context.getItemInHand(), hutPos);
            context.getPlayer().displayClientMessage(Component.translatable(
                "item.caravan.caravan_marker.bound",
                hutPos.getX(), hutPos.getY(), hutPos.getZ()).withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    /**
     * 潜行 + 右键空气：给予绑定小屋已记录的全部村民发光效果
     * （参照 Minecolonies 本体的“工人你在哪”卷轴，用存储的村民 UUID 定位实体）。
     */
    @Override
    public InteractionResultHolder<ItemStack> use(final Level level, final Player player, final InteractionHand hand)
    {
        if (level.isClientSide || !player.isShiftKeyDown())
        {
            return InteractionResultHolder.pass(player.getItemInHand(hand));
        }
        // 仅对点击空气生效：视线命中的是实体（如村民）时不发光。
        if (player.pick(5.0D, 1.0F, false).getType() == HitResult.Type.ENTITY)
        {
            return InteractionResultHolder.pass(player.getItemInHand(hand));
        }

        final ItemStack stack = player.getItemInHand(hand);
        final BlockPos hutPos = getBoundHut(stack);
        if (hutPos == null)
        {
            player.displayClientMessage(
                Component.translatable("item.caravan.caravan_marker.not_bound").withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResultHolder.fail(player.getItemInHand(hand));
        }

        final ServerLevel serverLevel = (ServerLevel) level;
        final IColony colony = IColonyManager.getInstance().getColonyByPosFromWorld(serverLevel, hutPos);
        final BuildingCaravanLeader building = colony == null
            ? null
            : colony.getServerBuildingManager().getBuilding(hutPos, BuildingCaravanLeader.class);
        final CaravanTradeModule module = building == null
            ? null
            : building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module == null)
        {
            player.displayClientMessage(
                Component.translatable("item.caravan.caravan_marker.not_bound").withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResultHolder.fail(player.getItemInHand(hand));
        }

        int stored = 0;
        int glowing = 0;
        for (final VillagerTradeEntry entry : module.getVillagers())
        {
            stored++;
            if (serverLevel.getEntity(entry.villagerId()) instanceof Villager villager)
            {
                villager.addEffect(new MobEffectInstance(MobEffects.GLOWING, 1200));
                glowing++;
            }
        }
        player.displayClientMessage(Component.translatable(
            "item.caravan.caravan_marker.highlighted", glowing, stored).withStyle(net.minecraft.ChatFormatting.GRAY), true);
        return InteractionResultHolder.success(player.getItemInHand(hand));
    }

    @Override
    public InteractionResult interactLivingEntity(
        final ItemStack stack,
        final Player player,
        final LivingEntity target,
        final InteractionHand hand)
    {
        if (!(target instanceof Villager) || !player.isShiftKeyDown())
        {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide)
        {
            // 客户端消耗本次交互，阻止继续回退到 use()（否则潜行点击村民也会触发发光）。
            return InteractionResult.SUCCESS;
        }
        final Villager villager = (Villager) target;

        final BlockPos hutPos = getBoundHut(stack);
        if (hutPos == null)
        {
            player.displayClientMessage(
                Component.translatable("item.caravan.caravan_marker.not_bound").withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResult.FAIL;
        }

        final ServerLevel level = (ServerLevel) player.level();
        final IColony colony = IColonyManager.getInstance().getColonyByPosFromWorld(level, hutPos);
        if (colony == null)
        {
            player.displayClientMessage(
                Component.translatable("item.caravan.caravan_marker.not_bound").withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResult.FAIL;
        }

        final BuildingCaravanLeader building = colony.getServerBuildingManager().getBuilding(hutPos, BuildingCaravanLeader.class);
        if (building == null)
        {
            player.displayClientMessage(
                Component.translatable("item.caravan.caravan_marker.not_bound").withStyle(net.minecraft.ChatFormatting.GRAY), true);
            return InteractionResult.FAIL;
        }

        final CaravanTradeModule module = building.getFirstModuleOccurance(CaravanTradeModule.class);
        if (module == null)
        {
            return InteractionResult.FAIL;
        }

        final int before = module.getTotalOfferCount();
        module.addVillagerTrades(villager, level);
        final int added = module.getTotalOfferCount() - before;
        player.displayClientMessage(Component.translatable(
            "item.caravan.caravan_marker.trades_written", added).withStyle(net.minecraft.ChatFormatting.GRAY), true);
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(
        final ItemStack stack,
        final net.minecraft.world.level.Level level,
        final List<Component> tooltip,
        final TooltipFlag flag)
    {
        super.appendHoverText(stack, level, tooltip, flag);

        final BlockPos boundHut = getBoundHut(stack);
        if (boundHut == null)
        {
            tooltip.add(Component.translatable("item.caravan.caravan_marker.tooltip.unbound"));
            return;
        }

        tooltip.add(Component.translatable("item.caravan.caravan_marker.tooltip.bound",
            boundHut.getX(), boundHut.getY(), boundHut.getZ()));
        tooltip.add(Component.translatable("item.caravan.caravan_marker.tooltip.sneak_hint"));
        tooltip.add(Component.translatable("item.caravan.caravan_marker.tooltip.highlight_hint"));
    }
}

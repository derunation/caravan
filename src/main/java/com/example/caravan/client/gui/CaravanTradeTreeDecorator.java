package com.example.caravan.client.gui;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.buildings.modules.CaravanTradeOrderRequest;
import com.example.caravan.colony.buildings.modules.CaravanTradeOrderRequestable;
import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.View;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 客户端请求树中“商队交易”行的装饰：
 * <pre>
 * [empty_slot_emerald 空槽纹理]  商队交易   [成本物品图标]→[产出物品图标, 角标16]
 *     商队小屋
 * </pre>
 * MineColonies 每行布局只有两个 ItemIcon 控件（requestStack/detailIcon）与一个 Image（deliveryImage）。
 * 左侧空槽纹理由请求自身的 getDisplayIcon() 走 Image 分支显示；本装饰器在行末尾补一个成本
 * ItemIcon、一个箭头文本，并移动 detailIcon（产出图标）到成本图标右侧。其它请求行保持原样。
 *
 * <p>所有异常都被吞掉并只记录一次：即便未来 MineColonies GUI 内部实现变化，也只是退回
 * 原生/无装饰的请求行，不会导致打开请求界面崩溃。</p>
 */
public final class CaravanTradeTreeDecorator
{
    private static final String COST_ICON_ID = "caravanTradeCostIcon";
    private static final String ARROW_TEXT_ID = "caravanTradeArrow";
    private static final int ICON_SIZE = 9;
    private static final int ICON_Y = 1;
    private static final int ARROW_Y = 2;
    private static final int DEFAULT_RESULT_X = 85;
    private static final int DEFAULT_RESULT_Y = 1;
    private static final int DEFAULT_RESULT_SIZE = 9;
    private static boolean warned;

    private CaravanTradeTreeDecorator()
    {
    }

    public static void decorateProviderRow(final Object provider, final int index, final Pane rowPane)
    {
        try
        {
            final Object request = findRequest(provider, index);
            final ItemIcon resultIcon = rowPane.findPaneOfTypeByID("detailIcon", ItemIcon.class);
            final Pane existingCost = rowPane.findPaneByID(COST_ICON_ID);
            final Pane existingArrow = rowPane.findPaneByID(ARROW_TEXT_ID);
            if (!(request instanceof CaravanTradeOrderRequest orderRequest))
            {
                // 行控件会被 ScrollingList 复用；还原原生 detailIcon 位置并隐藏我们的附加控件。
                if (existingCost != null)
                {
                    existingCost.setVisible(false);
                }
                if (existingArrow != null)
                {
                    existingArrow.setVisible(false);
                }
                if (resultIcon != null)
                {
                    resultIcon.setPosition(DEFAULT_RESULT_X, DEFAULT_RESULT_Y);
                    resultIcon.setSize(DEFAULT_RESULT_SIZE, DEFAULT_RESULT_SIZE);
                }
                return;
            }
            if (!(rowPane instanceof View view))
            {
                return;
            }
            final Text requester = rowPane.findPaneOfTypeByID("requester", Text.class);
            if (requester != null)
            {
                // MineColonies 在 displayStacks 为空（走 Image 分支）时不会设置 requester 文本；
                // 交易订单的 requester 固定是商队 resolver，所以这里直接补上。
                requester.setText(Component.translatable("com.caravan.gui.resolver_name"));
            }

            final Component prefix = orderRequest.getDisplayPrefix();
            final int textWidth = Minecraft.getInstance().font.width(prefix);
            final int costX = Math.max(64, 20 + textWidth + 3);
            final int arrowWidth = Math.max(6, Math.min(10, Minecraft.getInstance().font.width("→")));
            final int arrowX = costX + ICON_SIZE + 1;
            final int resultX = arrowX + arrowWidth + 1;

            final CaravanTradeOrderRequestable order = orderRequest.getRequest();
            ItemStack costStack = ItemStack.EMPTY;
            for (final ItemStack cost : order.getCosts())
            {
                if (!cost.isEmpty())
                {
                    costStack = cost.copy();
                    break;
                }
            }
            ItemIcon costIcon = existingCost instanceof ItemIcon icon ? icon : null;
            if (!costStack.isEmpty())
            {
                if (costIcon == null)
                {
                    costIcon = new ItemIcon();
                    costIcon.setID(COST_ICON_ID);
                    view.addChild(costIcon);
                }
                costIcon.setRenderItemDecorations(true);
                costIcon.setItem(costStack);
                costIcon.setPosition(costX, ICON_Y);
                costIcon.setSize(ICON_SIZE, ICON_SIZE);
                costIcon.setVisible(true);
            }
            else if (costIcon != null)
            {
                costIcon.setVisible(false);
            }

            Text arrow = existingArrow instanceof Text text ? text : null;
            if (arrow == null)
            {
                arrow = new Text();
                arrow.setID(ARROW_TEXT_ID);
                view.addChild(arrow);
            }
            arrow.setText(Component.literal("→").withStyle(ChatFormatting.BLACK));
            arrow.setPosition(arrowX, ARROW_Y);
            arrow.setSize(arrowWidth, 9);
            arrow.setVisible(costIcon != null && costIcon.isVisible());
            arrow.setTextColor(0x000000);
            arrow.setTextShadow(false);

            if (resultIcon != null)
            {
                resultIcon.setPosition(resultX, ICON_Y);
                resultIcon.setSize(ICON_SIZE, ICON_SIZE);
            }
        }
        catch (final Throwable ex)
        {
            if (!warned)
            {
                warned = true;
                CaravanMod.LOGGER.warn("Caravan: 请求树商队交易行装饰失败，回退为原生行渲染", ex);
            }
        }
    }

    /** 匿名 DataProvider.updateElement(index, rowPane) 中通过反射取对应的 IRequest（避免把 Mixin 写死到私有类型）。 */
    private static Object findRequest(final Object provider, final int index) throws Exception
    {
        final Field outerField = provider.getClass().getDeclaredField("this$0");
        outerField.setAccessible(true);
        final Object module = outerField.get(provider);
        Method getCached = null;
        Class<?> clazz = module.getClass();
        while (clazz != null && getCached == null)
        {
            try
            {
                getCached = clazz.getDeclaredMethod("getCachedOpenRequests");
            }
            catch (final NoSuchMethodException ignored)
            {
                clazz = clazz.getSuperclass();
            }
        }
        if (getCached == null)
        {
            return null;
        }
        getCached.setAccessible(true);
        final List<?> wrappers = (List<?>) getCached.invoke(module);
        if (index < 0 || index >= wrappers.size())
        {
            return null;
        }
        final Object wrapper = wrappers.get(index);
        final Method requestMethod = wrapper.getClass().getDeclaredMethod("request");
        requestMethod.setAccessible(true);
        return requestMethod.invoke(wrapper);
    }
}

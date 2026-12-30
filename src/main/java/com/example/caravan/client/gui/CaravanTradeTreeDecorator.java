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
 * [empty_slot_emerald 空槽纹理]  6× 商队交易   [绿宝石][书]→[附魔书]
 *     商队小屋
 * </pre>
 * 交易行的成本/产出图标全部由本装饰器统一绘制：按 {@code costs} 顺序逐个补上成本 ItemIcon，
 * 再画箭头与产出 ItemIcon，因此多成本交易（如附魔书的“绿宝石 + 书”）也能完整显示。
 * 原生 detailIcon 在交易行上会被隐藏，避免同一产出出现两次。
 * MineColonies 原生行的 requestStack/deliveryImage 用于左侧的 empty_slot_emerald 空槽纹理。
 *
 * <p>所有异常都被吞掉并只记录一次：即便未来 MineColonies GUI 内部实现变化，也只是退回
 * 原生/无装饰的请求行，不会导致打开请求界面崩溃。</p>
 */
public final class CaravanTradeTreeDecorator
{
    private static final String COST_ICON_ID_PREFIX = "caravanTradeCostIcon";
    private static final String ARROW_TEXT_ID = "caravanTradeArrow";
    private static final String RESULT_ICON_ID = "caravanTradeResultIcon";
    private static final int ICON_SIZE = 9;
    private static final int ICON_STEP = ICON_SIZE + 1;
    private static final int MAX_COST_ICONS = 2;
    private static final int ICON_Y = 1;
    private static final int ARROW_Y = 2;
    private static final int ICON_X_FALLBACK = 64;
    private static final int TEXT_X = 20;
    private static boolean warned;

    private CaravanTradeTreeDecorator()
    {
    }

    public static void decorateProviderRow(final Object provider, final int index, final Pane rowPane)
    {
        try
        {
            final Object request = findRequest(provider, index);
            final ItemIcon nativeResultIcon = rowPane.findPaneOfTypeByID("detailIcon", ItemIcon.class);
            if (!(request instanceof CaravanTradeOrderRequest orderRequest))
            {
                hideCustomControls(rowPane);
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

            final CaravanTradeOrderRequestable order = orderRequest.getRequest();
            final List<ItemStack> costs = order.getCosts();
            final int shownCosts = Math.min(MAX_COST_ICONS, costs.size());
            final ItemStack resultStack = orderRequest.getTaskStack();

            final Component prefix = orderRequest.getDisplayPrefix();
            final int textWidth = Minecraft.getInstance().font.width(prefix);
            final int arrowWidth = Math.max(6, Math.min(10, Minecraft.getInstance().font.width("→")));
            final int totalWidth = shownCosts * ICON_STEP + arrowWidth + 1 + (resultStack.isEmpty() ? 0 : ICON_SIZE);
            final int rightLimit = rowPane.getWidth() > 0 ? rowPane.getWidth() - 2 : 156;
            int costX = Math.max(ICON_X_FALLBACK, TEXT_X + textWidth + 3);
            if (costX + totalWidth > rightLimit)
            {
                costX = Math.max(TEXT_X, rightLimit - totalWidth);
            }
            final int arrowX = costX + shownCosts * ICON_STEP;
            final int resultX = arrowX + arrowWidth + 1;

            for (int i = 0; i < MAX_COST_ICONS; i++)
            {
                final ItemIcon costIcon = ensureItemIcon(view, rowPane, COST_ICON_ID_PREFIX + i);
                final ItemStack costStack = i < shownCosts ? costs.get(i) : ItemStack.EMPTY;
                if (!costStack.isEmpty())
                {
                    costIcon.setRenderItemDecorations(true);
                    costIcon.setItem(costStack.copy());
                    costIcon.setPosition(costX + i * ICON_STEP, ICON_Y);
                    costIcon.setSize(ICON_SIZE, ICON_SIZE);
                    costIcon.setVisible(true);
                }
                else
                {
                    costIcon.setVisible(false);
                }
            }

            final Text arrow = ensureArrow(view, rowPane);
            arrow.setText(Component.literal("→").withStyle(ChatFormatting.BLACK));
            arrow.setPosition(arrowX, ARROW_Y);
            arrow.setSize(arrowWidth, 9);
            arrow.setVisible(shownCosts > 0 || !resultStack.isEmpty());
            arrow.setTextColor(0x000000);
            arrow.setTextShadow(false);

            final ItemIcon resultIcon = ensureItemIcon(view, rowPane, RESULT_ICON_ID);
            if (!resultStack.isEmpty())
            {
                resultIcon.setRenderItemDecorations(true);
                resultIcon.setItem(resultStack.copy());
                resultIcon.setPosition(resultX, ICON_Y);
                resultIcon.setSize(ICON_SIZE, ICON_SIZE);
                resultIcon.setVisible(true);
            }
            else
            {
                resultIcon.setVisible(false);
            }

            // 产出图标已由本装饰器绘制，隐藏原生 detailIcon，避免重复或位置冲突。
            if (nativeResultIcon != null)
            {
                nativeResultIcon.setVisible(false);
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

    private static ItemIcon ensureItemIcon(final View view, final Pane rowPane, final String id)
    {
        final Pane existing = rowPane.findPaneByID(id);
        if (existing instanceof ItemIcon icon)
        {
            return icon;
        }
        final ItemIcon icon = new ItemIcon();
        icon.setID(id);
        view.addChild(icon);
        return icon;
    }

    private static Text ensureArrow(final View view, final Pane rowPane)
    {
        final Pane existing = rowPane.findPaneByID(ARROW_TEXT_ID);
        if (existing instanceof Text text)
        {
            return text;
        }
        final Text text = new Text();
        text.setID(ARROW_TEXT_ID);
        view.addChild(text);
        return text;
    }

    /** 行控件会被 ScrollingList 复用：非交易行要隐藏本装饰器添加的全部控件。 */
    private static void hideCustomControls(final Pane rowPane)
    {
        for (int i = 0; i < MAX_COST_ICONS; i++)
        {
            final Pane icon = rowPane.findPaneByID(COST_ICON_ID_PREFIX + i);
            if (icon != null)
            {
                icon.setVisible(false);
            }
        }
        final Pane arrow = rowPane.findPaneByID(ARROW_TEXT_ID);
        if (arrow != null)
        {
            arrow.setVisible(false);
        }
        final Pane result = rowPane.findPaneByID(RESULT_ICON_ID);
        if (result != null)
        {
            result.setVisible(false);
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

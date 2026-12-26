package com.example.caravan.mixin.client;

import com.example.caravan.client.gui.CaravanTradeTreeDecorator;
import com.ldtteam.blockui.Pane;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 仅用于客户端请求树行的显示增强：在 MineColonies 原生 RequestTreeWindowModule 的匿名
 * DataProvider.updateElement 返回前，为 CaravanTradeOrderRequest 行补上成本图标与箭头。
 * 不改变任何请求状态或服务端行为。
 */
@Mixin(targets = "com.minecolonies.core.client.gui.modules.RequestTreeWindowModule$1")
public abstract class RequestTreeWindowModuleUpdateMixin
{
    @Inject(method = "updateElement", at = @At("TAIL"), remap = false)
    private void caravan$decorateTradeRow(final int index, final Pane rowPane, final CallbackInfo ci)
    {
        CaravanTradeTreeDecorator.decorateProviderRow(this, index, rowPane);
    }
}

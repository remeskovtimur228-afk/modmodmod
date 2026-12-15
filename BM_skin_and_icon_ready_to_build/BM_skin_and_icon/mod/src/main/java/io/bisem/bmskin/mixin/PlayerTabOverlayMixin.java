package io.bisem.bmskin.mixin;

import io.bisem.bmskin.BmUsers;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Puts the Bisem logo glyph (U+E0B5, see assets/minecraft/font/default.json) in front of the nickname in Tab. */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    @Inject(method = "getNameForDisplay", at = @At("RETURN"), cancellable = true)
    private void bm$addIcon(PlayerInfo info, CallbackInfoReturnable<Component> cir) {
        if (BmUsers.isBm(info.getProfile().id())) {
            Component icon = Component.literal(" ").withStyle(ChatFormatting.WHITE);
            cir.setReturnValue(Component.empty().append(icon).append(cir.getReturnValue()));
        }
    }
}

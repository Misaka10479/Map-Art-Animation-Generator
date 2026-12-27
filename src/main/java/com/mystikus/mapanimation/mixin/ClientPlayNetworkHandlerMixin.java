// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation.mixin;

import com.mystikus.mapanimation.AutomationController;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class ClientPlayNetworkHandlerMixin {
    @Inject(method = "sendChatCommand", at = @At("HEAD"), cancellable = true)
    private void mapFrameRunner$interceptLocalCommand(String command, CallbackInfo ci) {
        if (command.equals("mapanim") || command.startsWith("mapanim ")) {
            ci.cancel();
            AutomationController.handleChatCommand(command);
        }
    }
}

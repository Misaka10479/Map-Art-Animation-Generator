// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation.mixin;

import com.mystikus.mapanimation.AutomationController;
import com.mystikus.mapanimation.MapAnimationClient;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientTickMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void mapFrameRunner$tickAutomation(CallbackInfo ci) {
        MinecraftClient client = (MinecraftClient) (Object) this;
        MapAnimationClient.tickClient(client);
        AutomationController.tick(client);
    }
}

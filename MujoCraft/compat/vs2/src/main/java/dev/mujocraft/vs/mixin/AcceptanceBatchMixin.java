package dev.mujocraft.vs.mixin;

import net.minecraft.test.TestFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;

/** Scope the explicitly requested isolated acceptance run, without altering normal game/test registration. */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.gametest.FabricGameTestHelper", remap = false)
public final class AcceptanceBatchMixin {
    @Inject(method = "getTestFunctions", at = @At("RETURN"), cancellable = true, remap = false)
    private static void selectAcceptanceBatch(CallbackInfoReturnable<Collection<TestFunction>> callback) {
        if (Boolean.getBoolean("mujocraft.vs.acceptance")) {
            callback.setReturnValue(callback.getReturnValue().stream()
                .filter(test -> test.getBatchId().equals("mujocraft_vs")).toList());
        }
    }
}

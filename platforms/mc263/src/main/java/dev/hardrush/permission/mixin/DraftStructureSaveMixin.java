package dev.hardrush.permission.mixin;

import dev.hardrush.permission.DraftCommandScope;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * No template is saved from a draft but by a real operator's structure block packet: a saved template replaces the
 * server's own of that name for every world (round generation, {@code place template}), and a powered structure block in
 * SAVE mode replaces it in memory even without writing it out.
 */
// TODO: [Refactor] 26.3 funnels the structure block (packet and redstone) and the test instance block's save through
// this static saveStructure. After a Minecraft upgrade check for other callers that write templates.
@Mixin(StructureBlockEntity.class)
public abstract class DraftStructureSaveMixin {
    @Inject(method = "saveStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/resources/Identifier;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Vec3i;ZLjava/lang/String;ZLjava/util/List;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void hardrush$noDraftTemplates(ServerLevel level, Identifier name, BlockPos pos, Vec3i size, boolean ignoreEntities,
            String author, boolean saveToDisk, List<Block> ignoreBlocks, CallbackInfoReturnable<Boolean> cir) {
        if (DraftCommandScope.refusesTemplateSave(level)) cir.setReturnValue(false);
    }
}

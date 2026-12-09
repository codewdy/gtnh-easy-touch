package io.github.wdy.easytouch.input;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;

/** Select only hotbar slots; never move inventory contents or send speculative slot changes. */
public final class AutoTool {
    private AutoTool() {}

    public static void select(Minecraft mc) {
        int slot = bestSlot(mc);
        if (slot >= 0) mc.thePlayer.inventory.currentItem = slot;
    }

    public static int bestSlot(Minecraft mc) {
        int current = mc.thePlayer == null ? -1 : mc.thePlayer.inventory.currentItem;
        if (mc.thePlayer == null || mc.theWorld == null || mc.currentScreen != null
                || !mc.inGameHasFocus || mc.playerController.isInCreativeMode()
                || mc.thePlayer.isUsingItem()) return current;
        MovingObjectPosition hit = mc.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return current;
        Block block = mc.theWorld.getBlock(hit.blockX, hit.blockY, hit.blockZ);
        if (block.isAir(mc.theWorld, hit.blockX, hit.blockY, hit.blockZ)
                || block.getBlockHardness(mc.theWorld, hit.blockX, hit.blockY, hit.blockZ) <= 0) return current;
        int metadata = mc.theWorld.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ);
        boolean requiresWrench = "wrench".equals(block.getHarvestTool(metadata));
        int original = mc.thePlayer.inventory.currentItem;
        int best = original;
        try {
            boolean suitable = !requiresWrench || isWrench(mc.thePlayer.getHeldItem());
            boolean harvest = block.canHarvestBlock(mc.thePlayer, metadata);
            float speed = block.getPlayerRelativeBlockHardness(mc.thePlayer, mc.theWorld, hit.blockX, hit.blockY, hit.blockZ);
            for (int slot = 0; slot < 9; slot++) {
                ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
                if (slot == original || stack == null || stack.stackSize <= 0) continue;
                if (requiresWrench && !isWrench(stack)) continue;
                mc.thePlayer.inventory.currentItem = slot;
                boolean candidateHarvest = block.canHarvestBlock(mc.thePlayer, metadata);
                float candidateSpeed = block.getPlayerRelativeBlockHardness(mc.thePlayer, mc.theWorld, hit.blockX, hit.blockY, hit.blockZ);
                if (candidateSpeed > 0 && (!suitable || (!harvest && candidateHarvest)
                        || (harvest == candidateHarvest && candidateSpeed > speed + 0.000001F))) {
                    suitable = true;
                    best = slot;
                    harvest = candidateHarvest;
                    speed = candidateSpeed;
                }
            }
        } finally {
            mc.thePlayer.inventory.currentItem = original;
        }
        return best;
    }

    private static boolean isWrench(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0) return false;
        // GT's getHarvestLevel ignores the requested tool class. Query its actual stats instead.
        for (Class<?> type = stack.getItem().getClass(); type != null; type = type.getSuperclass()) {
            if (!"gregtech.api.items.MetaGeneratedTool".equals(type.getName())) continue;
            try {
                Object stats = type.getMethod("getToolStats", ItemStack.class).invoke(stack.getItem(), stack);
                return stats != null && Boolean.TRUE.equals(
                        Class.forName("gregtech.api.interfaces.IToolStats").getMethod("isWrench").invoke(stats));
            } catch (ReflectiveOperationException e) {
                return false;
            }
        }
        return stack.getItem().getToolClasses(stack).contains("wrench");
    }

}

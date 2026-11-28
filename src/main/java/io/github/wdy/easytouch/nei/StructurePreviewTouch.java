package io.github.wdy.easytouch.nei;

import java.awt.Point;
import java.lang.reflect.Field;
import codechicken.lib.gui.GuiDraw;
import cpw.mods.fml.common.FMLLog;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.Level;

/** Seeds the optional structure viewer's frame-based drag origin before touch presses. */
public final class StructurePreviewTouch {
    private static boolean checked;
    private static Field lastX, lastY;
    private static Point position, origin;
    private static net.minecraft.client.gui.GuiScreen screen;
    private static boolean held;

    public static void move(float x, float y) {
        Minecraft mc = Minecraft.getMinecraft();
        position = GuiDraw.getMousePosition(
            (int) Math.max(0, Math.min(mc.displayWidth - 1, x * mc.displayWidth)),
            mc.displayHeight - (int) Math.max(0, Math.min(mc.displayHeight - 1, y * mc.displayHeight)));
    }

    public static void button(boolean down) {
        held = down;
        screen = down ? Minecraft.getMinecraft().currentScreen : null;
        origin = down && position != null ? new Point(position) : null;
    }

    private static boolean ownsPointer() {
        return held && position != null && screen == Minecraft.getMinecraft().currentScreen;
    }

    /** Render from the touch owner, independent of intervening SDL mouse updates. */
    public static Point mousePosition() {
        return ownsPointer() ? new Point(position) : GuiDraw.getMousePosition();
    }

    /** SDL can report a left press before our touch gesture has committed to dragging. */
    public static boolean isButtonDown(int button) {
        return io.github.wdy.easytouch.touch.TouchInput.hasNativeContacts()
            ? io.github.wdy.easytouch.touch.TouchInput.guiTouchButtonDown(button)
            : org.lwjgl.input.Mouse.isButtonDown(button);
    }

    private StructurePreviewTouch() {}

    public static void beforeDraw() {
        if (!ownsPointer() || origin == null) return;
        if (!(Minecraft.getMinecraft().currentScreen instanceof codechicken.nei.recipe.GuiRecipe)) return;
        try {
            if (!checked) {
                checked = true;
                Class<?> viewer;
                try {
                    viewer = Class.forName("blockrenderer6343.integration.nei.GuiMultiblockHandler");
                } catch (ClassNotFoundException absent) {
                    return;
                }
                Field x = viewer.getDeclaredField("lastGuiMouseX");
                Field y = viewer.getDeclaredField("lastGuiMouseY");
                x.setAccessible(true);
                y.setAccessible(true);
                lastX = x;
                lastY = y;
            }
            if (lastX == null) return;
            // A touch can teleport the pointer and press before the next preview frame.
            // Exclude that teleport while retaining subsequent movement in this frame.
            lastX.setInt(null, origin.x);
            lastY.setInt(null, origin.y);
            origin = null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            checked = true;
            lastX = lastY = null;
            FMLLog.log(Level.WARN, error, "[GTNH Easy Touch] Structure preview touch origin unavailable.");
        }
    }
}

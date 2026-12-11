package io.github.wdy.easytouch.touch;

import java.lang.reflect.Method;
import java.util.List;
import codechicken.nei.api.ShortcutInputHandler;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiUsageRecipe;
import io.github.wdy.easytouch.input.ItemTouchGesture;
import io.github.wdy.easytouch.nei.NeiFavoriteTreeShortcut;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraft.client.resources.I18n;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/** Optional BetterQuesting item gestures, without invoking reward selection on a tap. */
public final class QuestItemTouch {
    private static final QuestItemTouch INSTANCE = new QuestItemTouch();
    private static final int ROW = 22;
    private static final int MENU_HEIGHT = 4 * ROW;
    private final Minecraft mc = Minecraft.getMinecraft();
    private GuiScreen owner;
    private ItemStack stack;
    private String contact;
    private boolean open, dismissed, selectionMoved;
    private float selectionX, selectionY;
    private int left, top, pressed = -1;
    private final ItemTouchGesture gesture = new ItemTouchGesture(new ItemTouchGesture.Port() {
        public void hover(float x, float y) { new GuiTouchMouse(mc).move(x, y); }
        public void drag(TouchSample sample) { hover(sample.x, sample.y); }
        public void cancelDrag() { }
        public void menu() { open = true; }
    });
    public static void install() { MinecraftForge.EVENT_BUS.register(INSTANCE); }
    public static boolean accept(TouchSample sample) { return INSTANCE.touch(sample); }
    private void reset() { gesture.cancel(); owner = null; contact = null; stack = null; open = false; dismissed = selectionMoved = false; pressed = -1; }
    private static Object call(Object obj, String name) throws ReflectiveOperationException {
        return method(obj, name).invoke(obj);
    }
    private static Method method(Object obj, String name, Class<?>... types) throws ReflectiveOperationException {
        // BQ returns anonymous rectangle implementations (CanvasMinimum$1).
        // Their public methods still require access to the non-public declaring class.
        Method method = obj.getClass().getMethod(name, types);
        method.setAccessible(true);
        return method;
    }
    private ItemStack find(Object panel, int x, int y) throws ReflectiveOperationException {
        if (!(Boolean) call(panel, "isEnabled")) return null;
        Object rect = call(panel, "getTransform");
        if (!(Boolean) method(rect, "contains", int.class, int.class).invoke(rect, x, y)) return null;
        for (Class<?> c = panel.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals("betterquesting.api2.client.gui.panels.content.PanelItemSlot")) {
                Object value = call(panel, "getStoredValue");
                return value == null ? null : (ItemStack) call(value, "getBaseStack");
            }
        }
        Method children;
        try { children = method(panel, "getChildren"); }
        catch (NoSuchMethodException absent) { return null; }
        List<?> list = (List<?>) children.invoke(panel);
        for (Class<?> c = panel.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals("betterquesting.api2.client.gui.panels.lists.CanvasScrolling")) {
                float zoom = ((Number) call(panel, "getZoom")).floatValue();
                java.lang.reflect.Field sx = c.getDeclaredField("lsx"), sy = c.getDeclaredField("lsy");
                sx.setAccessible(true); sy.setAccessible(true);
                x = (int)((x - ((Number) call(rect, "getX")).intValue()) / zoom) + sx.getInt(panel);
                y = (int)((y - ((Number) call(rect, "getY")).intValue()) / zoom) + sy.getInt(panel);
                break;
            }
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            ItemStack item = find(list.get(i), x, y);
            if (item != null) return item;
        }
        return null;
    }
    private void clearNativeHover(Object panel) throws ReflectiveOperationException {
        for (Class<?> c = panel.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals("bq_standard.client.gui.panels.content.PanelInteractiveItemSlot")) {
                java.lang.reflect.Field hovered = c.getDeclaredField("isMouseHovered");
                hovered.setAccessible(true);
                hovered.setBoolean(panel, false);
                break;
            }
        }
        Method children;
        try { children = method(panel, "getChildren"); }
        catch (NoSuchMethodException absent) { return; }
        for (Object child : (List<?>) children.invoke(panel)) clearNativeHover(child);
    }
    private static void bookmark(ItemStack item) {
        try {
            Method save = ShortcutInputHandler.class.getDeclaredMethod("saveRecipeInBookmark",
                ItemStack.class, boolean.class, boolean.class);
            save.setAccessible(true);
            save.invoke(null, item, false, false);
        } catch (ReflectiveOperationException | RuntimeException error) {
            cpw.mods.fml.common.FMLLog.log(org.apache.logging.log4j.Level.WARN, error,
                "[GTNH Easy Touch] Quest item bookmark unavailable");
        }
    }
    private int row(int x, int y) {
        return x >= left && x < left + 100 && y >= top && y < top + MENU_HEIGHT ? (y - top) / ROW : -1;
    }
    private boolean touch(TouchSample s) {
        if (s.kind == TouchSample.Kind.RESET) { reset(); return false; }
        if (owner != mc.currentScreen || !Display.isActive()) reset();
        if (s.simulated() || !s.valid()) return false;
        String id = s.deviceId + ":" + s.fingerId;
        if (contact != null) {
            if (!contact.equals(id)) return true;
            if (dismissed) {
                if (s.kind == TouchSample.Kind.UP || s.kind == TouchSample.Kind.CANCEL) reset();
                return true;
            }
            if (pressed >= 0) {
                float dx = (s.x - selectionX) * mc.displayWidth;
                float dy = (s.y - selectionY) * mc.displayHeight;
                float slop = Math.max(6, Math.min(mc.displayWidth, mc.displayHeight) * .01f);
                selectionMoved |= dx * dx + dy * dy > slop * slop;
                if (s.kind == TouchSample.Kind.UP) {
                    int selected = row((int)(s.x * owner.width), (int)(s.y * owner.height));
                    ItemStack item = stack;
                    GuiScreen source = owner;
                    int action = pressed;
                    boolean activate = !selectionMoved && selected == action;
                    reset();
                    if (activate) {
                        if (action == 0) GuiCraftingRecipe.openRecipeGui("item", item);
                        else if (action == 1) GuiUsageRecipe.openRecipeGui("item", item);
                        else if (action == 2) bookmark(item);
                        else if (action == 3) NeiFavoriteTreeShortcut.openFavorite(source, item);
                    }
                    return true;
                }
            } else gesture.accept(s);
            if (s.kind == TouchSample.Kind.UP) contact = null;
            if (s.kind == TouchSample.Kind.CANCEL) reset();
            return true;
        }
        if (s.kind != TouchSample.Kind.DOWN) return open;
        GuiScreen gui = mc.currentScreen;
        if (gui == null || !gui.getClass().getName().equals("betterquesting.client.gui2.GuiQuest")) return false;
        int x = (int)(s.x * gui.width), y = (int)(s.y * gui.height);
        if (open) {
            pressed = row(x, y);
            contact = id;
            selectionX = s.x; selectionY = s.y; selectionMoved = false;
            if (pressed < 0) {
                gesture.cancel(); open = false; dismissed = true;
                TouchInput.cancelGuiTouch();
                return true;
            }
            return true;
        }
        try {
            ItemStack item = find(gui, x, y);
            if (item == null) {
                // Native BQ clicks consult a draw-time hover flag rather than click coordinates.
                clearNativeHover(gui);
                return false;
            }
            TouchInput.cancelGuiTouch();
            owner = gui; stack = item.copy(); contact = id;
            left = Math.max(0, Math.min(x, gui.width - 100));
            top = Math.max(0, Math.min(y, gui.height - MENU_HEIGHT));
            gesture.start(s, mc.displayWidth, mc.displayHeight);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            reset();
            cpw.mods.fml.common.FMLLog.log(org.apache.logging.log4j.Level.WARN, error,
                "[GTNH Easy Touch] Quest item lookup unavailable");
            return false;
        }
    }
    @SubscribeEvent public void draw(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (owner != mc.currentScreen || !Display.isActive()) { reset(); return; }
        if (event.gui != owner) return;
        gesture.tick(TouchInput.nanoTime());
        if (!open) return;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(0, 0, 600);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            Gui.drawRect(left, top, left + 100, top + MENU_HEIGHT, 0xF0202834);
            for (int i = 0; i < 4; i++) {
                mc.fontRenderer.drawStringWithShadow(I18n.format("easytouch.neiMenu." + (i + 1)),
                    left + 8, top + i * ROW + 7, 0xFFFFFF);
            }
        } finally { GL11.glPopMatrix(); GL11.glPopAttrib(); }
    }
}

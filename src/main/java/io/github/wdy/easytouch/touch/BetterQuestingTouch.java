package io.github.wdy.easytouch.touch;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.apache.logging.log4j.LogManager;

/** Optional BQ integration. Hold taps until release so dragging never opens a quest. */
public final class BetterQuestingTouch {
    private final Map<Long, TouchSample> fingers = new LinkedHashMap<>();
    private GuiScreen screen;
    private Object canvas, dismissTray;
    private TouchSample start;
    private boolean dragged, multi, failed, chapters;
    private double distance, centerX, centerY;

    public void reset() {
        fingers.clear(); screen = null; canvas = null; dismissTray = null; start = null;
        dragged = multi = failed = chapters = false; distance = 0;
    }
    private static Object call(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }
    private static int integer(Object target, String method) throws ReflectiveOperationException {
        return ((Number) call(target, method)).intValue();
    }
    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target);
    }
    private boolean contains(Object panel, int x, int y) throws ReflectiveOperationException {
        if (panel == null || !(Boolean) call(panel, "isEnabled")) return false;
        Object rect = call(panel, "getTransform");
        return (Boolean) rect.getClass().getMethod("contains", int.class, int.class).invoke(rect, x, y);
    }
    private void scroll(String axis, double value) throws ReflectiveOperationException {
        if (chapters && axis.equals("Y")) {
            Object bounds = call(canvas, "getScrollBounds");
            int minimum = integer(bounds, "getY");
            value = Math.max(minimum, Math.min(minimum + integer(bounds, "getHeight"), value));
        }
        canvas.getClass().getMethod("setScroll" + axis, int.class).invoke(canvas, (int) Math.round(value));
    }
    public boolean accept(TouchSample s) {
        Minecraft mc = Minecraft.getMinecraft();
        if (s.kind == TouchSample.Kind.RESET) { reset(); return false; }
        if (mc.currentScreen == null || !mc.currentScreen.getClass().getName().equals("betterquesting.client.gui2.GuiQuestLines")) {
            reset(); return false;
        }
        if (screen != mc.currentScreen) { reset(); screen = mc.currentScreen; }
        if (failed || s.simulated() || !s.valid()) return false;
        boolean owned = !fingers.isEmpty();
        try {
            int x = (int) (s.x * screen.width), y = (int) (s.y * screen.height);
            if (s.kind == TouchSample.Kind.DOWN) {
                if (!owned) {
                    // The chapter tray overlays the quest canvas. Select the visible list first,
                    // but leave its scrollbar and tray controls to the normal GUI mouse path.
                    dismissTray = null;
                    for (String name : new String[]{"cvChapterTray", "cvDescTray"}) {
                        Object tray = field(screen, name);
                        if (tray != null && (Boolean) call(tray, "isTrayOpen")) {
                            Object rect = call(tray, "getTransform");
                            if (x >= integer(rect, "getX") + integer(rect, "getWidth"))
                                dismissTray = tray;
                        }
                    }
                    Object chapterTray = field(screen, "cvChapterTray");
                    Object chapterList = field(screen, "cvLines");
                    chapters = contains(chapterTray, x, y) && contains(chapterList, x, y);
                    if (chapters) canvas = chapterList;
                    else {
                        canvas = field(screen, "cvQuest");
                        if (dismissTray == null && !contains(canvas, x, y)) return false;
                        for (String tray : new String[]{"cvChapterTray", "cvDescTray"})
                            if (contains(field(screen, tray), x, y)) return false;
                    }
                    start = s; dragged = multi = false; distance = 0;
                    TouchInput.cancelGuiTouch();
                } else if (s.deviceId != start.deviceId) return true;
                fingers.put(s.fingerId, s);
                if (fingers.size() > 1) { multi = true; distance = 0; }
            } else {
                if (!owned || s.deviceId != start.deviceId || !fingers.containsKey(s.fingerId)) return owned;
                if (s.kind == TouchSample.Kind.UP || s.kind == TouchSample.Kind.CANCEL) {
                    fingers.remove(s.fingerId); distance = 0;
                    if (fingers.isEmpty() && !dragged && !multi && s.kind == TouchSample.Kind.UP) {
                        if (dismissTray != null) {
                            // Match BQ's own collapse button, including the surrounding frame.
                            field(screen, "cvFrame").getClass().getMethod("setTrayState", boolean.class, long.class)
                                .invoke(field(screen, "cvFrame"), true, 200L);
                            dismissTray.getClass().getMethod("setTrayState", boolean.class, long.class)
                                .invoke(dismissTray, false, 200L);
                            dismissTray = null;
                            return true;
                        }
                        screen.getClass().getMethod("onMouseClick", int.class, int.class, int.class).invoke(screen, x, y, 0);
                        screen.getClass().getMethod("onMouseRelease", int.class, int.class, int.class).invoke(screen, x, y, 0);
                    }
                    return true;
                }
                fingers.put(s.fingerId, s);
            }
            if (dismissTray != null) {
                dragged |= Math.hypot((s.x-start.x)*mc.displayWidth, (s.y-start.y)*mc.displayHeight) > 12;
                return true;
            }
            TouchSample[] pair = fingers.values().toArray(new TouchSample[0]);
            double cx = pair[0].x * screen.width, cy = pair[0].y * screen.height;
            float zoom = ((Number) call(canvas, "getZoom")).floatValue();
            if (pair.length == 2 && !chapters) {
                cx = (pair[0].x + pair[1].x) * screen.width / 2.0;
                cy = (pair[0].y + pair[1].y) * screen.height / 2.0;
                double d = Math.hypot((pair[0].x-pair[1].x)*mc.displayWidth, (pair[0].y-pair[1].y)*mc.displayHeight);
                if (distance >= 12 && d >= 12) {
                    Object rect = call(canvas, "getTransform");
                    int ox = integer(rect, "getX"), oy = integer(rect, "getY");
                    double wx = integer(canvas, "getScrollX") + (centerX-ox)/zoom;
                    double wy = integer(canvas, "getScrollY") + (centerY-oy)/zoom;
                    canvas.getClass().getMethod("setZoom", float.class).invoke(canvas, (float)Math.max(0.1, Math.min(4, zoom*d/distance)));
                    zoom = ((Number) call(canvas, "getZoom")).floatValue();
                    scroll("X", wx-(cx-ox)/zoom); scroll("Y", wy-(cy-oy)/zoom);
                }
                distance = d;
            } else if (pair.length == 1 && !multi) {
                if (!dragged && Math.hypot((s.x-start.x)*mc.displayWidth, (s.y-start.y)*mc.displayHeight) > 12) dragged = true;
                if (dragged) {
                    if (!chapters) scroll("X", integer(canvas, "getScrollX")-(cx-centerX)/zoom);
                    scroll("Y", integer(canvas, "getScrollY")-(cy-centerY)/zoom);
                }
            } else distance = 0;
            centerX = cx; centerY = cy;
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            failed = true; fingers.clear();
            LogManager.getLogger("GTNH Easy Touch").warn("BetterQuesting touch integration unavailable", e);
            return owned;
        }
    }
}

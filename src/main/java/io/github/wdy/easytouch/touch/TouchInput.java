package io.github.wdy.easytouch.touch;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.github.wdy.easytouch.TouchConfig;
import io.github.wdy.easytouch.ClientInput;
import io.github.wdy.easytouch.input.TouchMouse;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjglx.input.Mouse;
import static org.lwjgl.sdl.SDLTimer.SDL_GetTicksNS;
import org.lwjglx.opengl.Display;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_EVENTS;
import static org.lwjgl.sdl.SDLInit.SDL_WasInit;

/** Owns the native source and forwards copied events on the client thread. */
// Keep SDL3 references intact; legacy input/window calls must explicitly use the lwjgl3ify shim.
@Lwjgl3Aware
public final class TouchInput {
    private static TouchInput installed;
    private static java.util.function.Predicate<TouchSample> guiInterceptor;
    private static java.util.function.Predicate<TouchSample> tooltipInterceptor;

    public static void setGuiInterceptor(java.util.function.Predicate<TouchSample> interceptor) {
        guiInterceptor = interceptor;
    }
    private SdlTouchMouseFilter mouseFilter;
    private static final Logger LOG = LogManager.getLogger("GTNH Easy Touch");
    private final Minecraft mc = Minecraft.getMinecraft();
    final TouchQueue queue = new TouchQueue(1024);
    final TouchTracker tracker = new TouchTracker();
    SdlTouchSource source;
    String status;
    private final boolean logEvents;
    private final TouchConfig config;
    private boolean active;
    private boolean openRequested;
    private final GuiTouchMouse guiMousePort;
    private final TouchMouse guiMouse;
    private final BetterQuestingTouch questTouch = new BetterQuestingTouch();
    private final io.github.wdy.easytouch.map.JourneyMapTouch mapTouch = new io.github.wdy.easytouch.map.JourneyMapTouch();

    private TouchInput(TouchConfig config) {
        this.config = config;
        guiMousePort = new GuiTouchMouse(mc, config);
        guiMouse = new TouchMouse(guiMousePort);
        logEvents = config.touchLogEvents;
        try {
            if (SDL_WasInit(SDL_INIT_EVENTS) == 0 || Display.sdlWindowId == 0) {
                throw new IllegalStateException("SDL3 events or the lwjgl3ify SDL window are not initialized");
            }
            if (!config.touchEnabled) {
                status = "disabled";
                return;
            }
            source = new SdlTouchSource(queue, () -> Display.sdlWindowId);
            mouseFilter = new SdlTouchMouseFilter(() -> Display.sdlWindowId, queue::nativeTouchSeen);
            status = "ready";
            LOG.info("[Touch] SDL3 event watch ready; {}. Open /easytouch touch to inspect contacts.",
                source.enabledTypes);
        } catch (RuntimeException | LinkageError error) {
            throw new IllegalStateException("GTNH Easy Touch requires lwjgl3ify 3.0.37+ with a working SDL3 backend "
                + "(GTNH 2.9.0 RC2 modern Java edition). Cannot initialize touch input.", error);
        }
    }

    public static void install(TouchConfig config) {
        final TouchInput input = new TouchInput(config);
        installed = input;
        if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
            io.github.wdy.easytouch.nei.DockedTooltips.install(config);
            tooltipInterceptor = io.github.wdy.easytouch.nei.DockedTooltips::acceptTouch;
        }
        MinecraftForge.EVENT_BUS.register(input);
        FMLCommonHandler.instance().bus().register(input);
        ClientCommandHandler.instance.registerCommand(new CommandBase() {
            @Override public String getCommandName() { return "easytouch"; }
            @Override public String getCommandUsage(ICommandSender sender) { return "/easytouch touch|layout"; }
            @Override public int getRequiredPermissionLevel() { return 0; }
            @Override public boolean canCommandSenderUseCommand(ICommandSender sender) { return true; }
            @Override public void processCommand(ICommandSender sender, String[] args) {
                if (!input.active) {
                    sender.addChatMessage(new net.minecraft.util.ChatComponentText("Easy Touch: 等待首次原生触摸输入后启用。"));
                    return;
                }
                if (args.length == 1 && "layout".equalsIgnoreCase(args[0])) {
                    io.github.wdy.easytouch.layout.TouchButtons.instance.openRequested = true;
                    return;
                }
                if (args.length != 1 || !"touch".equalsIgnoreCase(args[0])) {
                    throw new WrongUsageException(getCommandUsage(sender));
                }
                // Chat closes its GUI after submitting a command; open on the following tick.
                input.openRequested = true;
            }
        });
    }

    public static boolean isActive() { return installed != null && installed.active; }

    public static boolean guiAwaitingSecond() { return installed != null && installed.guiMouse.awaitingSecond(); }

    public static boolean hasNativeContacts() {
        return installed != null && installed.active && installed.tracker.nativeCount() > 0;
    }

    public static boolean guiTouchButtonDown(int button) {
        return installed != null && installed.guiMouse.held()
            && installed.guiMousePort.buttonMask() == (button == 0 ? 1 : button == 1 ? 4 : 2);
    }

    public static boolean guiMouseHeld() { return installed != null && installed.guiMouse.held(); }

    /** Lets an item gesture use the same mouse owner and physical-button merging as ordinary GUI touch. */
    public static void dragGuiTouch(TouchSample sample) {
        if (installed != null) {
            installed.guiMouse.accept(sample);
            installed.syncMouseButtons();
        }
    }

    public static void cancelGuiTouch() {
        if (installed != null) { installed.guiMouse.cancel(); installed.syncMouseButtons(); }
    }

    public static long nanoTime() { return installed == null ? 0 : SDL_GetTicksNS(); }

    public static boolean mouseButtonDown(int button) {
        TouchInput input = installed;
        return input != null && input.active && input.mouseFilter != null && "ready".equals(input.status)
            ? input.mouseFilter.physicalButtonDown(button) : Mouse.isButtonDown(button);
    }

    private void syncMouseButtons() {
        if ((active || queue.nativeTouchSeen()) && mouseFilter != null && "ready".equals(status)) {
            // SDL's aggregate includes the synthetic mouse we filtered. Publish only real buttons + our GUI owner.
            io.github.wdy.easytouch.layout.TouchButtons buttons =
                io.github.wdy.easytouch.layout.TouchButtons.instance;
            Mouse.sdlMouseButtonFlags = mouseFilter.physicalButtons() | (guiMouse.held() ? guiMousePort.buttonMask() : 0)
                | (buttons == null ? 0 : buttons.mouseFlags());
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void render(TickEvent.RenderTickEvent event) {
        // The first native DOWN may arrive during Display.update, before the next
        // client tick activates touch. SDL already exposes its synthetic left
        // button then; mask it before a GUI can rotate from the old pointer position.
        syncMouseButtons();
        if (!active) return;
        if (!Display.isActive() || mc.currentScreen == null) guiMouse.cancel();
        // Display.update overwrites SDL button flags even on frames without a client tick.
        // Restore our owners before Mouse Tweaks (NORMAL priority) samples right-button state.
        syncMouseButtons();
        if (event.phase == TickEvent.Phase.START && Display.isActive()
                && (mc.currentScreen == null
                    || io.github.wdy.easytouch.layout.TouchButtons.instance.mouseControlActive())) {
            // Sample world camera drags and GUI pointer motion every frame, not only at 20 Hz.
            // Button transitions remain queued for vanilla's next input loop.
            dispatchPending();
            io.github.wdy.easytouch.layout.TouchButtons.instance.flushMouseMotion();
            syncMouseButtons();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        queue.focus(Display.isActive());
        if (source != null && "ready".equals(status)
            && (source.failure() != null || mouseFilter.failure() != null)) {
            status = "failed";
            LOG.warn("[Touch] SDL3 input stopped after a callback error.",
                source.failure() != null ? source.failure() : mouseFilter.failure());
            guiMouse.cancel();
            mouseFilter.close();
            try { source.close(); }
            catch (RuntimeException | LinkageError error) { LOG.warn("[Touch] Cannot unregister event watch.", error); }
        }
        dispatchPending();
        if (!active) return;
        if (Display.isActive()) mapTouch.tick(nanoTime());
        else { mapTouch.reset(); questTouch.reset(); }
        guiMouse.tick(nanoTime());
        io.github.wdy.easytouch.layout.TouchButtons.instance.tickMouse(nanoTime());
        io.github.wdy.easytouch.layout.TouchButtons.instance.flushMouse();
        if (!Display.isActive() || mc.currentScreen == null) guiMouse.cancel();
        syncMouseButtons();
        if (openRequested) {
            openRequested = false;
            if (Display.isActive()) mc.displayGuiScreen(new TouchDebugScreen(this, mc.currentScreen));
        }
    }

    private void dispatchPending() {
        java.util.List<TouchSample> pending = queue.drain();
        if (!active && queue.nativeTouchSeen() && "ready".equals(status)) {
            // Install touch gameplay/UI hooks only on the client thread, before forwarding the first touch.
            ClientInput.install(config);
            ClientInput.installNeiTouch();
            active = true;
            LOG.info("[Touch] First native touch detected; Easy Touch enabled for this session.");
        }
        for (TouchSample sample : pending) {
            tracker.accept(sample);
            if (!active) continue;
            TouchInputEvent forwarded = new TouchInputEvent(sample);
            // Overlay buttons own their contacts before underlying GUI gestures see them.
            forwarded.consumed = io.github.wdy.easytouch.layout.TouchButtons.instance.accept(sample);
            if (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET)
                forwarded.consumed |= QuestItemTouch.accept(sample);
            if (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET)
                forwarded.consumed |= questTouch.accept(sample);
            if (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET)
                forwarded.consumed |= mapTouch.accept(sample);
            if (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET)
                forwarded.consumed |= io.github.wdy.easytouch.smeltery.SmelteryTouch.accept(sample);
            if (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET) forwarded.consumed |= VendingTouch.accept(sample);
            if (tooltipInterceptor != null && (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET))
                forwarded.consumed |= tooltipInterceptor.test(sample);
            if (guiInterceptor != null && (!forwarded.consumed || sample.kind == TouchSample.Kind.RESET)) {
                forwarded.consumed |= guiInterceptor.test(sample);
            }
            if (!forwarded.consumed) guiMouse.accept(sample);
            MinecraftForge.EVENT_BUS.post(forwarded);
            if (logEvents && sample.kind != TouchSample.Kind.MOVE) {
                LOG.info("[Touch] {} device={} finger={} simulated={} window={} x={} y={}",
                    sample.kind, sample.deviceId, sample.fingerId, sample.simulated(), sample.windowId, sample.x, sample.y);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void gui(GuiOpenEvent event) {
        // Drop queued GUI contacts before returning to gameplay (and vice versa).
        mapTouch.reset(); questTouch.reset();
        queue.reset();
        guiMouse.cancel();
        syncMouseButtons();
    }

    @SubscribeEvent
    public void unload(WorldEvent.Unload event) {
        if (event.world.isRemote) {
            mapTouch.reset(); questTouch.reset();
        queue.reset();
            guiMouse.cancel();
            syncMouseButtons();
        }
    }
}

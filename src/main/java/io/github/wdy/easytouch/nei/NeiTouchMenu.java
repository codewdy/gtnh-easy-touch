package io.github.wdy.easytouch.nei;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import codechicken.nei.CollapsibleItems;
import codechicken.nei.ItemsPanelGrid;
import codechicken.nei.ItemPanel;
import codechicken.nei.NEIClientUtils;
import java.util.HashMap;
import java.util.Map;
import codechicken.nei.ItemPanels;
import codechicken.nei.LayoutManager;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.Widget;
import codechicken.nei.api.ShortcutInputHandler;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiUsageRecipe;
import codechicken.nei.recipe.widget.RecipeWidget;
import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import io.github.wdy.easytouch.touch.GuiTouchMouse;
import io.github.wdy.easytouch.input.ItemTouchGesture;
import io.github.wdy.easytouch.touch.TouchInput;
import io.github.wdy.easytouch.touch.TouchSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;
import net.minecraft.inventory.Slot;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import org.apache.logging.log4j.Level;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/** Captures panel contacts before GUI mouse injection; ordinary mouse input stays native. */
public final class NeiTouchMenu implements codechicken.nei.guihook.IContainerInputHandler {
    private boolean mouseSliding;
    private String canvasContact;
    private GuiContainer canvasScreen;
    private final ItemTouchGesture canvasGesture = new ItemTouchGesture(new ItemTouchGesture.Port() {
        public void hover(float x, float y) { new GuiTouchMouse(Minecraft.getMinecraft()).move(x, y); }
        public void drag(TouchSample sample) { TouchInput.dragGuiTouch(sample); }
        public void cancelDrag() { TouchInput.cancelGuiTouch(); }
        public void menu() { }
    });
    private static final int ROW = 22;
    private static final int[] PANEL_ACTIONS = {1, 2, 3, 4};
    private static final int[] GROUP_EXPAND_ACTIONS = {1, 2, 3, 4, 13};
    private static final int[] GROUP_COLLAPSE_ACTIONS = {1, 2, 3, 4, 14};
    private static final int[] RECIPE_ACTIONS = {1, 2, 3};
    private static final int[] INVENTORY_ACTIONS = {5, 6};
    private static final int[] INVENTORY_NEI_ACTIONS = {1, 2, 3, 4, 7};
    private static final int[] QUANTITY_ACTIONS = {9, 10, 11, 12};
    private ItemStack[] alternatives;
    private int choiceOffset, choicePressed = -1;
    private String choiceContact;
    private float choiceStartX, choiceStartY;
    private int choiceStartOffset;
    private boolean choiceDragged;
    private int quantity, maximum;
    private AeItemTarget aeTargets;
    private AeItemTarget.Selection aeSelection, pendingAe;
    private int requested, received, awaiting;
    private long deadline;
    private int[] actions = PANEL_ACTIONS;
    private final Minecraft mc = Minecraft.getMinecraft();
    private final Map<String, Integer> contacts = new HashMap<>();
    private final Method bookmark;
    private final Field forceExpand;
    private int groupIndex = -1;
    private final NeiRecipeTouchTarget recipeTargets;
    private NeiRecipeTouchTarget.Selection recipeSelection;
    private final ContainerItemTarget inventoryTargets;
    private ContainerItemTarget.Selection inventorySelection;
    private final StorageItemTarget storageTargets = new StorageItemTarget();
    private ItemStack storageSelection;
    private GuiContainer screen;
    private ItemStack stack;
    private Widget panel;
    private float touchX, touchY;
    private int itemX, itemY, left, top, width;
    private boolean failed, menuOpen;
    private String holdContact;
    private final ItemTouchGesture gesture;

    private NeiTouchMenu() throws ReflectiveOperationException {
        forceExpand = ItemsPanelGrid.class.getDeclaredField("forceExpand");
        forceExpand.setAccessible(true);
        // RC2 exposes no public entry point for the complete unmodified A-key operation.
        bookmark = ShortcutInputHandler.class.getDeclaredMethod("saveRecipeInBookmark",
            ItemStack.class, boolean.class, boolean.class);
        bookmark.setAccessible(true);
        recipeTargets = new NeiRecipeTouchTarget();
        inventoryTargets = new ContainerItemTarget();
        try { aeTargets = new AeItemTarget(); }
        catch (ReflectiveOperationException | LinkageError error) {
            FMLLog.log(Level.WARN, error, "[GTNH Easy Touch] AE quantity pickup unavailable.");
        }
        gesture = new ItemTouchGesture(new ItemTouchGesture.Port() {
            public void hover(float x, float y) { new GuiTouchMouse(mc).move(x, y); }
            public void drag(TouchSample sample) {
                // GuiRecipe handles widget clicks before GuiContainerManager's input handlers.
                // A drag replays DOWN too, so suppress it as well as a stationary tap.
                if (recipeSelection != null || panel instanceof codechicken.nei.recipe.GuiRecipeCatalyst
                        || panel instanceof NeiRecipeTouchTarget.TreeItemWidget) { hover(sample.x, sample.y); return; }
                TouchInput.dragGuiTouch(sample);
            }
            public void cancelDrag() { TouchInput.cancelGuiTouch(); }
            public void menu() {
                menuOpen = true; sizeMenu();
            }
            public void tap(TouchSample down, TouchSample up) {
                if (recipeSelection != null || panel instanceof codechicken.nei.recipe.GuiRecipeCatalyst
                        || panel instanceof NeiRecipeTouchTarget.TreeItemWidget) return;
                TouchInput.dragGuiTouch(down);
                TouchInput.dragGuiTouch(up);
            }
        });
    }

    public static void install() {
        try {
            NeiTouchMenu menu = new NeiTouchMenu();
            DockedTooltips.setMenuPriority(sample -> {
                String id = sample.deviceId + ":" + sample.fingerId;
                return menu.contacts.containsKey(id) || menu.screen != null
                    && menu.hit((int) (sample.x * menu.screen.width), (int) (sample.y * menu.screen.height)) >= 0;
            });
            NeiSearchTouch search = new NeiSearchTouch();
            TouchInput.setGuiInterceptor(sample -> {
                boolean consumed = menu.accept(sample);
                if (!consumed || sample.kind == TouchSample.Kind.RESET) consumed |= search.accept(sample);
                return consumed;
            });
            MinecraftForge.EVENT_BUS.register(search);
            FMLCommonHandler.instance().bus().register(search);
            // Consume item clicks before NEI opens recipes or handles panel actions.
            codechicken.nei.guihook.GuiContainerManager.inputHandlers.addFirst(menu);
            MinecraftForge.EVENT_BUS.register(menu);
            FMLCommonHandler.instance().bus().register(menu);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            FMLLog.log(Level.WARN, error, "[GTNH Easy Touch] NEI touch menu unavailable.");
        }
    }

    private Widget panelAt(int x, int y) {
        if (!NEIClientConfig.isLoaded() || LayoutManager.instance() == null) return null;
        Widget widget = LayoutManager.instance().getWidgetUnderMouse(x, y);
        return widget == ItemPanels.itemPanel || widget == ItemPanels.bookmarkPanel ? widget : null;
    }

    private ItemStack stackAt(GuiContainer gui, Widget widget, int x, int y) throws ReflectiveOperationException {
        if (widget instanceof codechicken.nei.recipe.GuiRecipeCatalyst) {
            codechicken.nei.PositionedStack machine =
                ((codechicken.nei.recipe.GuiRecipeCatalyst) widget).getPositionedStackMouseOver(x, y);
            return machine == null ? null : machine.item;
        }
        ItemStack item = widget.getStackMouseOver(x, y);
        if (item != null || !(widget instanceof RecipeWidget)) return item;
        item = recipeTargets.tinkerFluid((RecipeWidget) widget, x, y);
        if (item != null) return item;
        // Fluid widgets expose their display stacks through NEI object handlers,
        // rather than the recipe's PositionedStack list. Use explicit touch coordinates.
        for (codechicken.nei.guihook.IContainerObjectHandler handler
                : codechicken.nei.guihook.GuiContainerManager.objectHandlers) {
            item = handler.getStackUnderMouse(gui, x, y);
            if (item != null) return item;
        }
        return null;
    }

    private boolean choosing() { return actions.length > 0 && actions[0] >= 100; }

    private int visibleRows() {
        return choosing() ? Math.min(actions.length, Math.max(1, (screen.height - 8) / ROW)) : actions.length;
    }

    private int hit(int x, int y) {
        if (!menuOpen || stack == null || x < left || x >= left + width || y < top || y >= top + ROW * visibleRows()) return -1;
        int index = (y - top) / ROW + (choosing() ? choiceOffset : 0);
        return index < actions.length ? index : -1;
    }

    private boolean accept(TouchSample sample) {
        if (sample.kind == TouchSample.Kind.RESET) { pendingAe = null; close(); canvasGesture.cancel(); canvasContact = null; canvasScreen = null; contacts.clear(); return false; }
        if (sample.simulated() || !sample.valid()) return false;
        String id = sample.deviceId + ":" + sample.fingerId;
        try {
            if (screen != null && (mc.currentScreen != screen || !Display.isActive())) close();
            if (pendingAe != null && sample.kind == TouchSample.Kind.DOWN) {
                pendingAe = null;
                contacts.put(id, -1);
                return true;
            }
            if (canvasContact != null && (mc.currentScreen != canvasScreen || !Display.isActive())) {
                canvasGesture.cancel();
                canvasContact = null;
                canvasScreen = null;
            }
            if (id.equals(canvasContact)) {
                canvasGesture.accept(sample);
                if (sample.kind == TouchSample.Kind.UP || sample.kind == TouchSample.Kind.CANCEL) {
                    canvasContact = null;
                    canvasScreen = null;
                }
                return true;
            }
            Integer captured = contacts.get(id);
            if (captured != null) {
                if (id.equals(choiceContact) && screen != null && choosing()) {
                    float dx = (sample.x - choiceStartX) * mc.displayWidth;
                    float dy = (sample.y - choiceStartY) * mc.displayHeight;
                    if (dx * dx + dy * dy > 100) choiceDragged = true;
                    if (choiceDragged) {
                        int shift = Math.round((choiceStartY - sample.y) * screen.height / ROW);
                        choiceOffset = Math.max(0, Math.min(actions.length - visibleRows(), choiceStartOffset + shift));
                    }
                    if (sample.kind == TouchSample.Kind.UP || sample.kind == TouchSample.Kind.CANCEL) {
                        choicePressed = -1;
                        choiceContact = null;
                        contacts.remove(id);
                        int row = hit((int) (sample.x * screen.width), (int) (sample.y * screen.height));
                        if (sample.kind == TouchSample.Kind.UP && !choiceDragged && row >= 0 && captured == actions[row]) select(row);
                    }
                    return true;
                }
                if (captured == 10 && screen != null && actions == QUANTITY_ACTIONS) {
                    if (sample.kind != TouchSample.Kind.CANCEL) slide((int) (sample.x * screen.width));
                }
                if (id.equals(holdContact)) {
                    if (!gesture.dragging() && !targetCurrent()) close();
                    else gesture.accept(sample);
                    if (sample.kind == TouchSample.Kind.CANCEL) close();
                    if (sample.kind == TouchSample.Kind.UP) {
                        holdContact = null;
                        if (!menuOpen) close();
                    }
                }
                if (sample.kind == TouchSample.Kind.UP || sample.kind == TouchSample.Kind.CANCEL) {
                    contacts.remove(id);
                    if (sample.kind == TouchSample.Kind.UP && screen != null && captured >= 0) {
                        int row = hit((int)(sample.x * screen.width), (int)(sample.y * screen.height));
                        if (row >= 0 && captured == actions[row]) select(row);
                    }
                }
                return true;
            }
            if (failed || !(mc.currentScreen instanceof GuiContainer) || !Display.isActive()) return false;
            GuiContainer gui = (GuiContainer) mc.currentScreen;
            int x = (int)(sample.x * gui.width), y = (int)(sample.y * gui.height);
            if (stack != null) {
                if (sample.kind == TouchSample.Kind.DOWN) {
                    int row = hit(x, y);
                    contacts.put(id, row < 0 ? -1 : actions[row]);
                    if (row >= 0 && choosing() && choiceContact == null) {
                        choiceContact = id;
                        choicePressed = row;
                        choiceStartX = sample.x; choiceStartY = sample.y;
                        choiceStartOffset = choiceOffset; choiceDragged = false;
                    } else if (choosing() && choiceContact != null) contacts.put(id, -1);
                    if (menuOpen && row < 0) close();
                    else if (row >= 0 && actions[row] == 10) slide(x);
                }
                return true;
            }
            if (sample.kind != TouchSample.Kind.DOWN || TouchInput.guiMouseHeld()
                    || TouchInput.guiAwaitingSecond()) return false;
            Widget target = panelAt(x, y);
            if (target == null) target = recipeTargets.widgetAt(gui, x, y);
            if (target == null && recipeTargets.treeCanvasAt(gui, x, y)) {
                // Blank canvas taps dismiss hover without replaying a native left click.
                // Movement still replays the press so NEI can pan the canvas.
                canvasContact = id;
                canvasScreen = gui;
                canvasGesture.start(sample, mc.displayWidth, mc.displayHeight);
                return true;
            }
            // EZ Storage overlays its virtual items on empty InventoryBasic slots.
            // Resolve the displayed item first so those placeholders cannot mask it.
            ItemStack storage = target == null ? storageTargets.at(gui, x, y) : null;
            Slot slot = target == null && storage == null ? inventoryTargets.at(gui, x, y) : null;
            AeItemTarget.Selection ae = target == null && storage == null && slot == null && aeTargets != null
                ? aeTargets.at(gui, x, y) : null;
            // Preserve normal placement/distribution while the cursor already carries a stack.
            if ((slot != null || ae != null || storage != null) && (mc.thePlayer == null || mc.thePlayer.inventory.getItemStack() != null)) return false;
            ItemStack item = target != null ? stackAt(gui, target, x, y) : slot != null ? slot.getStack() : ae != null ? ae.item : storage;
            if (item == null || ItemPanels.bookmarkPanel.inEditingState()
                    || ItemPanels.itemPanel.draggedStack != null) return false;
            screen = gui;
            panel = target;
            recipeSelection = target instanceof RecipeWidget
                ? new NeiRecipeTouchTarget.Selection((RecipeWidget) target, x, y) : null;
            if (recipeSelection != null) {
                codechicken.nei.PositionedStack positioned = recipeSelection.widget.getPositionedStackMouseOver(x, y);
                if (positioned != null) {
                    positioned = positioned.copy();
                    positioned.generatePermutations();
                    java.util.List<ItemStack> choices = new java.util.ArrayList<>();
                    for (ItemStack candidate : positioned.items) {
                        if (candidate == null) continue;
                        boolean duplicate = false;
                        for (ItemStack existing : choices)
                            if (ItemStack.areItemStacksEqual(existing, candidate)) { duplicate = true; break; }
                        if (!duplicate) choices.add(candidate.copy());
                    }
                    if (choices.size() > 1) alternatives = choices.toArray(new ItemStack[0]);
                }
            }
            aeSelection = ae;
            storageSelection = storage == null ? null : storage.copy();
            inventorySelection = slot == null ? null : new ContainerItemTarget.Selection(gui, slot);
            actions = inventorySelection != null || aeSelection != null || storageSelection != null ? INVENTORY_ACTIONS
                : recipeSelection == null ? PANEL_ACTIONS : RECIPE_ACTIONS;
            groupIndex = -1;
            if (target == ItemPanels.itemPanel && !forceExpand.getBoolean(ItemPanels.itemPanel.getGrid())) {
                ItemPanel.ItemPanelSlot group = ItemPanels.itemPanel.getSlotMouseOver(x, y);
                if (group != null && group.groupIndex >= 0 && group.groupSize > 1) {
                    groupIndex = group.groupIndex;
                    actions = group.extended ? GROUP_COLLAPSE_ACTIONS : GROUP_EXPAND_ACTIONS;
                }
            }
            if (alternatives != null) { choiceOffset = 0; choiceActions(); }
            menuOpen = false;
            holdContact = id;
            stack = item.copy();
            touchX = sample.x; touchY = sample.y;
            itemX = x; itemY = y;
            sizeMenu();
            contacts.put(id, -1); // Opening release must never choose the first row.
            gesture.start(sample, mc.displayWidth, mc.displayHeight);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            fail(error);
            return true;
        }
    }

    private void choiceActions() {
        actions = new int[alternatives.length];
        for (int i = 0; i < actions.length; i++) actions[i] = 100 + i;
    }

    private void sizeMenu() {
        width = actions == QUANTITY_ACTIONS ? Math.min(180, screen.width - 4) : 64;
        for (int i = 0; i < actions.length; i++) width = Math.max(width, mc.fontRenderer.getStringWidth(label(i)) + (actions[i] >= 100 ? 32 : 20));
        width = Math.min(width, screen.width - 8);
        left = Math.max(4, Math.min(itemX, screen.width - width - 4));
        top = Math.max(4, Math.min(itemY, screen.height - ROW * visibleRows() - 4));
    }

    private boolean targetCurrent() throws ReflectiveOperationException {
        if (screen == null || mc.currentScreen != screen || !Display.isActive()) return false;
        if (storageSelection != null) return mc.thePlayer != null
            && mc.thePlayer.inventory.getItemStack() == null
            && ItemStack.areItemStacksEqual(storageSelection, storageTargets.at(screen, itemX, itemY));
        if (aeSelection != null) return aeSelection.current()
            && mc.thePlayer.inventory.getItemStack() == null;
        if (inventorySelection != null) {
            // MUI replaces coordinate lookup with its frame-cached hovered slot.
            // The pointer is now over the menu; validate the captured slot directly.
            Slot current = inventorySelection.slot;
            return inventorySelection.matches(screen, current) && mc.thePlayer != null
                && mc.thePlayer.inventory.getItemStack() == null
                && ItemStack.areItemStacksEqual(stack, current.getStack());
        }
        Widget currentWidget = panelAt(itemX, itemY);
        if (currentWidget == null) currentWidget = recipeTargets.widgetAt(screen, itemX, itemY);
        // Candidate stacks are snapshots. NEI may advance the grouped recipe while this panel is open.
        if (recipeSelection != null && alternatives != null) return currentWidget == recipeSelection.widget;
        if (recipeSelection != null && (!(currentWidget instanceof RecipeWidget)
                || !recipeSelection.matches((RecipeWidget) currentWidget, itemX, itemY))) return false;
        ItemStack current = currentWidget == panel ? stackAt(screen, panel, itemX, itemY) : null;
        // A page/filter/bookmark change must not act on a different item at the old position.
        return current != null && ItemStack.areItemStacksEqual(stack, current);
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (pendingAe != null) {
            try { tickAe(); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                pendingAe = null;
                FMLLog.log(Level.WARN, error, "[GTNH Easy Touch] AE pickup stopped.");
            }
        }
        if (screen == null) return;
        try {
            if (mc.currentScreen != screen || !Display.isActive()) close();
            else if (!gesture.dragging()) {
                if (!targetCurrent()) close();
                else gesture.tick(TouchInput.nanoTime());
            }
        } catch (RuntimeException | LinkageError | ReflectiveOperationException error) {
            fail(error);
        }
    }

    private void fail(Throwable error) {
        failed = true;
        close();
        FMLLog.log(Level.WARN, error, "[GTNH Easy Touch] Disabling incompatible NEI touch menu.");
    }

    private void select(int row) throws ReflectiveOperationException {
        if (!targetCurrent()) { close(); return; }
        int action = actions[row];
        if (action >= 100) {
            stack = alternatives[action - 100].copy();
            actions = RECIPE_ACTIONS;
            sizeMenu();
            return;
        }
        if (action == 6 || action == 7) {
            actions = action == 6 ? INVENTORY_NEI_ACTIONS : INVENTORY_ACTIONS;
            sizeMenu();
            return;
        }
        if (!enabled(row)) return;
        if (action == 5) {
            maximum = storageSelection != null ? Math.min(storageSelection.stackSize, storageSelection.getMaxStackSize())
                : aeSelection != null ? aeSelection.maximum : inventorySelection.slot.getStack().stackSize;
            quantity = Math.max(1, (maximum + 1) / 2);
            actions = QUANTITY_ACTIONS;
            sizeMenu();
            return;
        }
        if (action == 9 || action == 10) return;
        if (action == 12) { close(); return; }
        if (action == 11) {
            if (storageSelection != null) {
                SingleplayerStorageSplit.request(screen, storageSelection, quantity);
            } else if (aeSelection != null) {
                pendingAe = aeSelection;
                requested = quantity; received = 0; awaiting = 0;
                deadline = System.currentTimeMillis() + 3000;
            } else if (inventorySelection != null) inventorySelection.split(screen, quantity);
            close();
            return;
        }
        if (action == 13 || action == 14) {
            if (panel == ItemPanels.itemPanel && !forceExpand.getBoolean(ItemPanels.itemPanel.getGrid())) {
                ItemPanel.ItemPanelSlot group = ItemPanels.itemPanel.getSlotMouseOver(itemX, itemY);
                if (group != null && group.groupIndex == groupIndex && groupIndex >= 0 && group.groupSize > 1) {
                    CollapsibleItems.setExpanded(groupIndex, action == 13);
                    ItemsPanelGrid grid = ItemPanels.itemPanel.getGrid();
                    grid.setItems(grid.rawItems);
                    NEIClientUtils.playClickSound();
                }
            }
            close();
            return;
        }
        ItemStack selected = stack;
        boolean liquidTank = recipeSelection != null
            && recipeTargets.tinkerFluid(recipeSelection.widget, itemX, itemY) != null;
        Object lookup = liquidTank ? codechicken.nei.recipe.StackInfo.getFluid(selected) : selected;
        String lookupType = liquidTank ? "liquid" : "item";
        GuiContainer source = screen;
        new GuiTouchMouse(mc).move(touchX, touchY);
        close();
        if (action == 1) GuiCraftingRecipe.openRecipeGui(lookupType, lookup);
        else if (action == 2) GuiUsageRecipe.openRecipeGui(lookupType, lookup);
        else if (action == 3) bookmark.invoke(null, selected, false, false);
        else if (action == 4) NeiFavoriteTreeShortcut.openFavorite(source);
    }

    private boolean enabled(int row) {
        if (actions[row] == 5) return storageSelection != null && SingleplayerStorageSplit.available()
            && storageSelection.stackSize > 1 && storageSelection.getMaxStackSize() > 1
            || aeSelection != null || inventorySelection != null && inventorySelection.canSplit();
        return true;
    }

    private String label(int row) {
        if (actions[row] >= 100) return alternatives[actions[row] - 100].getDisplayName();
        if (actions[row] == 9) return I18n.format("easytouch.split.quantity", quantity, maximum);
        if (actions[row] == 10) return "";
        return I18n.format("easytouch.neiMenu." + actions[row]);
    }

    private void slide(int x) {
        int span = Math.max(1, width - 24);
        quantity = 1 + Math.round(Math.max(0, Math.min(span, x - left - 12)) * (maximum - 1f) / span);
    }

    private void tickAe() throws ReflectiveOperationException {
        if (!pendingAe.current() || !Display.isActive()) { pendingAe = null; return; }
        ItemStack hand = mc.thePlayer.inventory.getItemStack();
        int count = hand == null ? 0 : hand.stackSize;
        if (hand != null && (!hand.isItemEqual(pendingAe.item)
            || !ItemStack.areItemStackTagsEqual(hand, pendingAe.item))) { pendingAe = null; return; }
        if (awaiting != 0) {
            if (count == awaiting) { received = count; awaiting = 0; }
            else if (count != received || System.currentTimeMillis() >= deadline) {
                mc.thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText(
                    I18n.format("easytouch.split.stopped", count, requested)));
                pendingAe = null;
                return;
            } else return;
        } else if (count != received) { pendingAe = null; return; }
        if (received >= requested) { pendingAe = null; return; }
        pendingAe.takeOne();
        awaiting = received + 1;
        deadline = System.currentTimeMillis() + 3000;
    }
    private void close() {
        gesture.cancel();
        alternatives = null;
        choiceContact = null; choiceOffset = 0; choicePressed = -1;
        screen = null; stack = null; panel = null; recipeSelection = null; inventorySelection = null;
        storageSelection = null;
        holdContact = null; menuOpen = false; aeSelection = null; mouseSliding = false;
    }

    @Override public boolean mouseClicked(GuiContainer gui, int x, int y, int button) {
        if (pendingAe != null) { pendingAe = null; return true; }
        if (gui != screen || !menuOpen) {
            if (!TouchInput.isActive() || (button != 0 && button != 1)
                    || !NEIClientConfig.isLoaded() || !NEIClientConfig.isEnabled()
                    || NEIClientConfig.isHidden()) return false;
            try {
                Widget target = panelAt(x, y);
                if (target == null) target = recipeTargets.widgetAt(gui, x, y);
                return target != null && stackAt(gui, target, x, y) != null;
            } catch (ReflectiveOperationException error) { fail(error); return false; }
        }
        try {
            int row = hit(x, y);
            if (button != 0 || row < 0) close();
            else if (choosing()) {
                choicePressed = row; choiceDragged = false;
                choiceStartX = x / (float) screen.width; choiceStartY = y / (float) screen.height;
                choiceStartOffset = choiceOffset;
            }
            else if (actions[row] == 10) { mouseSliding = true; slide(x); }
            else select(row);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) { fail(error); }
        return true;
    }
    @Override public void onMouseDragged(GuiContainer gui, int x, int y, int button, long time) {
        if (gui == screen && choosing() && choicePressed >= 0 && choiceContact == null) {
            float dx = x - choiceStartX * screen.width, dy = y - choiceStartY * screen.height;
            if (dx * dx + dy * dy > 16) choiceDragged = true;
            if (choiceDragged) {
                choiceOffset = Math.max(0, Math.min(actions.length - visibleRows(), choiceStartOffset - Math.round(dy / ROW)));
            }
        }
        if (mouseSliding && gui == screen) slide(x);
    }
    @Override public void onMouseUp(GuiContainer gui, int x, int y, int button) {
        mouseSliding = false;
        if (gui == screen && choosing() && choicePressed >= 0 && choiceContact == null) {
            int selected = choicePressed;
            choicePressed = -1;
            try {
                if (!choiceDragged && hit(x, y) == selected) select(selected);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) { fail(error); }
        }
    }
    @Override public boolean mouseScrolled(GuiContainer gui, int x, int y, int scroll) {
        if (gui != screen || !menuOpen) return false;
        if (choosing()) choiceOffset = Math.max(0, Math.min(actions.length - visibleRows(), choiceOffset - Integer.signum(scroll)));
        if (actions == QUANTITY_ACTIONS) quantity = Math.max(1, Math.min(maximum, quantity + Integer.signum(scroll)));
        return true;
    }
    @Override public boolean keyTyped(GuiContainer gui, char c, int key) {
        pendingAe = null;
        if (gui != screen || !menuOpen) return false;
        // Leave native tooltip paging/modifier keys and NEI shortcuts available.
        if (key != org.lwjgl.input.Keyboard.KEY_ESCAPE) return false;
        close();
        return true;
    }
    @Override public void onKeyTyped(GuiContainer gui, char c, int key) { pendingAe = null; }
    @Override public boolean lastKeyTyped(GuiContainer gui, char c, int key) { return false; }
    @Override public void onMouseClicked(GuiContainer gui, int x, int y, int button) { }
    @Override public void onMouseScrolled(GuiContainer gui, int x, int y, int scroll) { pendingAe = null; }

    @SubscribeEvent
    public void gui(GuiOpenEvent event) {
        pendingAe = null; close();
        canvasGesture.cancel(); canvasContact = null; canvasScreen = null;
    }

    @SubscribeEvent
    public void draw(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (pendingAe != null && event.gui == pendingAe.gui && Display.isActive()) {
            mc.fontRenderer.drawStringWithShadow(I18n.format("easytouch.split.progress", received, requested), 8, 8, 0xffffff);
        }
        if (!menuOpen || stack == null || event.gui != screen || !Display.isActive()) return;
        GL11.glPushMatrix();
        GL11.glTranslatef(0, 0, 500);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        try {
            Gui.drawRect(left - 1, top - 1, left + width + 1, top + ROW * visibleRows() + 1, 0xff777777);
            int first = choosing() ? choiceOffset : 0;
            for (int i = first; i < first + visibleRows(); i++) {
                int y = top + (i - first) * ROW;
                Gui.drawRect(left, y, left + width, y + ROW, 0xf0202020);
                if (i > 0) Gui.drawRect(left + 4, y, left + width - 4, y + 1, 0xff555555);
                if (actions[i] == 10) {
                    int knob = left + 12 + (maximum <= 1 ? 0 : Math.round((width - 24f) * (quantity - 1) / (maximum - 1)));
                    Gui.drawRect(left + 12, y + 9, left + width - 12, y + 13, 0xff777777);
                    Gui.drawRect(left + 12, y + 9, knob, y + 13, 0xff55bbff);
                    Gui.drawRect(knob - 4, y + 3, knob + 5, y + ROW - 3, 0xffeeeeee);
                }
                if (actions[i] >= 100) {
                    net.minecraft.client.renderer.RenderHelper.enableGUIStandardItemLighting();
                    codechicken.nei.guihook.GuiContainerManager.drawItem(left + 4, y + 3, alternatives[actions[i] - 100]);
                    net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
                    GL11.glDisable(GL11.GL_DEPTH_TEST);
                }
                mc.fontRenderer.drawStringWithShadow(mc.fontRenderer.trimStringToWidth(label(i), width - (actions[i] >= 100 ? 32 : 20)), left + (actions[i] >= 100 ? 26 : 10), y + (ROW - 8) / 2, enabled(i) ? 0xffffff : 0x777777);
            }
        } finally {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glPopMatrix();
        }
    }
}

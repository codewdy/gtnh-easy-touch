package io.github.wdy.easytouch.nei;

import java.awt.geom.Point2D;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import codechicken.nei.NEIClientUtils;
import codechicken.nei.bookmark.BookmarkGrid;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.tree.CraftingTreeGraph;
import codechicken.nei.bookmark.tree.GuiCraftingTree;

/** Uses RC2's native hit testing with item-count targets without changing global keyboard state. */
final class NeiTreeQuantityScroll {
    private final Field canvas;
    private final Field graph;
    private final Field ingredient;
    private final Method mousePosition;
    private final Method isInWidget;
    private final Method isDragging;
    private final Method nodeAt;
    private final Method rebuild;

    NeiTreeQuantityScroll() throws ReflectiveOperationException {
        // The canvas and node classes are package-private in NEI 2.8.155.
        canvas = field(GuiCraftingTree.class, "canvas");
        Class<?> canvasType = canvas.getType();
        graph = field(canvasType, "graph");
        mousePosition = method(GuiCraftingTree.class, "getMousePosition");
        isInWidget = method(canvasType, "isInWidget", int.class, int.class);
        isDragging = method(canvasType, "isDragging");
        nodeAt = method(canvasType, "getNodeMouseOver", Point2D.class);
        ingredient = field(nodeAt.getReturnType(), "ingrItem");
        rebuild = method(GuiCraftingTree.class, "rebuildTree", nodeAt.getReturnType());
    }

    BookmarkItem outputUnderMouse(GuiCraftingTree tree) throws ReflectiveOperationException {
        Object view = canvas.get(tree);
        if (view == null || (Boolean) isDragging.invoke(view)) return null;
        // Use NEI's precise screen coordinates, including its GUI scale and canvas zoom/pan.
        // The input handler's integer coordinates and last frame's hovered node may differ.
        Point2D mouse = (Point2D) mousePosition.invoke(tree);
        if (!(Boolean) isInWidget.invoke(view, (int) mouse.getX(), (int) mouse.getY())) return null;
        Object node = nodeAt.invoke(view, mouse);
        if (node == null || !((CraftingTreeGraph) graph.get(view)).roots.contains(node)) return null;
        BookmarkItem item = (BookmarkItem) ingredient.get(node);
        return item != null && item.recipeId != null ? item : null;
    }

    boolean canvasAt(GuiCraftingTree tree, int x, int y) throws ReflectiveOperationException {
        Object view = canvas.get(tree);
        return view != null && (Boolean) isInWidget.invoke(view, x, y);
    }

    net.minecraft.item.ItemStack itemAt(GuiCraftingTree tree, int x, int y)
            throws ReflectiveOperationException {
        Object view = canvas.get(tree);
        if (view == null || (Boolean) isDragging.invoke(view)
                || !(Boolean) isInWidget.invoke(view, x, y)) return null;
        Object node = nodeAt.invoke(view, new Point2D.Double(x, y));
        if (node == null) return null;
        BookmarkItem item = (BookmarkItem) ingredient.get(node);
        return item == null ? null : item.itemStack;
    }

    List<BookmarkItem> outputs(GuiCraftingTree tree) throws ReflectiveOperationException {
        List<BookmarkItem> outputs = new ArrayList<>();
        Object view = canvas.get(tree);
        if (view == null) return outputs;
        for (Object node : ((CraftingTreeGraph) graph.get(view)).roots) {
            BookmarkItem item = (BookmarkItem) ingredient.get(node);
            if (item != null && item.recipeId != null) outputs.add(item);
        }
        return outputs;
    }

    void changeAmount(GuiCraftingTree tree, BookmarkGrid bookmarks, int groupId, BookmarkItem item, int wheel)
            throws ReflectiveOperationException {
        long step = NEIClientUtils.altKey() ? NEIClientUtils.getScrollMultiplier(item.itemStack) : 1;
        changeFixedSteps(tree, bookmarks, groupId, item, (int) (wheel > 0 ? step : -step));
    }

    void changeFixedSteps(GuiCraftingTree tree, BookmarkGrid bookmarks, int groupId, BookmarkItem item, int steps)
            throws ReflectiveOperationException {
        Long exact = ExactCraftingTargets.get(bookmarks, item);
        long current = exact == null ? item.getStackSize(item.getAmount()) : exact;
        // Graph nodes may include inherited demand; read the root's native multiplier instead.
        if (exact == null) {
            Long batches = bookmarks.createRecipeChainMath(groupId).outputRecipes.get(item.recipeId);
            if (batches != null) current = item.getStackSize(item.getAmount(batches));
        }
        long amount = steps == Integer.MIN_VALUE
            ? maximum(tree, bookmarks, groupId, item) : ExactCraftingTargets.adjusted(current, steps);
        if (amount <= 0) return;
        ExactCraftingTargets.set(bookmarks, item, amount);
        long batches = InitialCraftingQuantity.above(amount - 1,
            count -> item.getStackSize(item.getAmount(count)));
        for (int index : bookmarks.createChainItems(groupId).keySet()) {
            BookmarkItem stored = bookmarks.getBookmarkItem(index);
            if (stored.equalsRecipe(item.recipeId, groupId) && !stored.emptyFactor()) {
                stored.multiplier = batches;
            }
        }
        bookmarks.onItemsChanged();
        rebuild.invoke(tree, new Object[] {null});
    }

    private long maximum(GuiCraftingTree tree, BookmarkGrid bookmarks, int groupId, BookmarkItem item) throws ReflectiveOperationException {
        net.minecraft.client.gui.inventory.GuiContainer source = tree.getFirstScreen();
        if (source == null || source == tree || source.inventorySlots == null) return 0;
        codechicken.nei.ItemStackAmount inventory =
            codechicken.nei.recipe.AutoCraftingManager.getInventoryItems(source);
        // EZStorage's installed NEI mixin already includes core storage here.
        // Use the same inventory source as the native crafting tree, exactly once.
        long low = 0, high = Integer.MAX_VALUE;
        while (low < high) {
            long middle = low + (high - low + 1) / 2;
            codechicken.nei.recipe.chain.RecipeChainMath plan = bookmarks.createRecipeChainMath(groupId);
            plan.outputRecipes.clear();
            plan.outputRecipes.put(item.recipeId, middle);
            plan.initialItems.clear();
            for (net.minecraft.item.ItemStack stack : inventory.values()) {
                plan.initialItems.add(BookmarkItem.of(groupId, codechicken.nei.recipe.StackInfo.withAmount(
                    stack, inventory.getOrDefault(stack, 0L))));
            }
            plan.refresh();
            // getMissedItems also includes surplus outputs; only unresolved ingredient
            // demand prevents crafting. NEI has already deducted stock and reusable tools.
            boolean missing = false;
            for (BookmarkItem ingredient : plan.recipeIngredients) {
                if (!plan.requiredAmount.containsKey(plan.preferredItems.get(ingredient))
                        && plan.requiredAmount.getOrDefault(ingredient, ingredient.getAmount()) > 0) {
                    missing = true;
                    break;
                }
            }
            if (!missing) low = middle;
            else high = middle - 1;
        }
        return Math.min(Integer.MAX_VALUE, item.getStackSize(item.getAmount(low)));
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static Method method(Class<?> owner, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        Method result = owner.getDeclaredMethod(name, parameters);
        result.setAccessible(true);
        return result;
    }
}

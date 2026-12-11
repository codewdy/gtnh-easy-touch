package io.github.wdy.easytouch.nei;

import codechicken.nei.FavoriteRecipes;
import codechicken.nei.ItemPanels;
import codechicken.nei.KeyManager;
import codechicken.nei.LayoutManager;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.NEIClientUtils;
import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.recipe.GuiFavoriteButton;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.RecipeHandlerRef;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;

/** Extends NEI's existing tree key to items, using the same favorite recipe expansion. */
public final class NeiFavoriteTreeShortcut {
    static final String KEY = "bookmark.open_crafting_tree";

    private NeiFavoriteTreeShortcut() { }

    static RecipeId favoriteUnderMouse(GuiContainer gui) {
        if (!canUse(gui)) return null;
        ItemStack hovered = GuiContainerManager.getStackMouseOver(gui);
        if (hovered == null) return null;
        // NEI handles metadata/NBT/fluids and prefers manual favorites to generated favorites.
        RecipeId recipe = FavoriteRecipes.getFavorite(hovered);
        // A favorite item alone is a stop-expanding marker, not a saved crafting recipe.
        return recipe != null && !FavoriteRecipes.FAVORITE_ITEM.equals(recipe.getHandlerName()) ? recipe : null;
    }

    static boolean canUse(GuiScreen gui) {
        Minecraft mc = Minecraft.getMinecraft();
        // Native recipe buttons can already have opened a tree before the last-key callbacks.
        // Never act on their old screen, or while a NEI text widget owns the keyboard.
        return gui != null && mc.currentScreen == gui && mc.thePlayer != null && mc.theWorld != null
            && !mc.thePlayer.isDead && Display.isActive() && NEIClientConfig.isLoaded()
            && LayoutManager.getInputFocused() == null && ItemPanels.bookmarkPanel != null
            && !ItemPanels.bookmarkPanel.inEditingState();
    }

    static boolean open(GuiContainer gui, int keyCode) {
        // Follow the user's NEI binding, and react only to that key's own non-repeat event.
        if (keyCode <= Keyboard.KEY_NONE || keyCode != KeyManager.getKeyCode(KEY)
                || Keyboard.isRepeatEvent() || !KeyManager.isHashDown(KEY, NEIClientUtils.SHIFT_HASH)) return false;
        return openFavorite(gui);
    }

    static boolean openFavorite(GuiContainer gui) {
        RecipeId favorite = favoriteUnderMouse(gui);
        if (favorite == null) return false;
        return openFavoriteRecipe(favorite);
    }

    /** Opens the same favorite tree for an explicit item on a non-container screen. */
    public static boolean openFavorite(GuiScreen gui, ItemStack item) {
        if (!canUse(gui) || item == null) return false;
        RecipeId favorite = FavoriteRecipes.getFavorite(item);
        if (favorite == null || FavoriteRecipes.FAVORITE_ITEM.equals(favorite.getHandlerName())) return false;
        return openFavoriteRecipe(favorite);
    }

    private static boolean openFavoriteRecipe(RecipeId favorite) {
        RecipeHandlerRef recipe = RecipeHandlerRef.of(favorite);
        if (recipe == null) return false;

        return openRecipe(new GuiFavoriteButton(recipe, 0, 0));
    }

    static boolean openRecipe(GuiFavoriteButton favoriteButton) {
        return TemporaryCraftingTree.open(favoriteButton);
    }
}

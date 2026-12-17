package net.domcraft.exchange;

import org.bukkit.inventory.ItemStack;

/** Registered on the main thread by a cooperating plugin, before admin reload.
 * Resolve a stable formal ID; preserve PDC/meta. No console give or name matching.
 */
@FunctionalInterface
public interface ItemResolver {
    ItemStack resolve(String itemId);
}

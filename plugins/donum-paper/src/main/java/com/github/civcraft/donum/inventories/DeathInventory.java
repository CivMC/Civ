package com.github.civcraft.donum.inventories;

import java.util.Date;
import java.util.UUID;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;


public class DeathInventory extends AbstractInventoryStorage {

    private boolean returned;
    private Date deathTime;
    private int id;
    private Date returnedTime;

    /**
     * @param returnedTime When it was last returned, or null if it never was, or was returned before return times
     *                     were recorded
     */
    public DeathInventory(int id, UUID owner, ItemMap inventory, boolean returned, Date deathTime, Date returnedTime) {
        super(owner, inventory);
        this.returned = returned;
        this.id = id;
        this.deathTime = deathTime;
        this.returnedTime = returnedTime;
    }

    public boolean wasReturned() {
        return returned;
    }

    /**
     * Marks it as returned just now.
     */
    public void markReturned() {
        this.returned = true;
        this.returnedTime = new Date();
    }

    /**
     * @return When it was last returned, or null if it never was, or was returned before return times were recorded
     */
    public Date getReturnedTime() {
        return returnedTime;
    }

    public Date getDeathTime() {
        return deathTime;
    }

    public int getID() {
        return id;
    }

}

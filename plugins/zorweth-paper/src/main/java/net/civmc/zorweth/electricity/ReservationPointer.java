package net.civmc.zorweth.electricity;

public class ReservationPointer {
    protected ElectricityNetwork reservation;
    protected int refCount = 0;
    protected int reservedPerTick = 0;

    protected ReservationPointer(ElectricityNetwork reservation) {
        this.reservation = reservation;
    }

    protected void increment() {
        refCount++;
    }

    protected void decrement() {
        refCount--;
    }
}

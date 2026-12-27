package ru.spark108.core.energy;

import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.capabilities.BlockCapability;
import ru.spark108.core.StackInteger;

/**
 * Sided, exact energy transactions in whole RF. Call on the logical server thread.
 * Amounts are non-negative. Implementations never mutate an argument, return independent
 * snapshots and do not change balances, reservations or counters during a simulation.
 * A committed transfer returns the amount actually moved, at most the requested amount.
 * Prefer this capability to FE when both describe the same port.
 */
public interface IStackEnergyStorage {
    BlockCapability<IStackEnergyStorage, Direction> BLOCK = BlockCapability.createSided(
            ResourceLocation.fromNamespaceAndPath("spark108core", "stack_energy"), IStackEnergyStorage.class);

    StackInteger receiveEnergy(StackInteger amount, boolean simulate);
    StackInteger extractEnergy(StackInteger amount, boolean simulate);
    StackInteger getEnergyStored();

    /** Returns -1 for a store without a capacity limit. */
    StackInteger getMaxEnergyStored();

    boolean canReceive();
    boolean canExtract();
}

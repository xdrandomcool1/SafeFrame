package com.childsafety.engine.family

/**
 * 2.18.0, several children: which child's family the current thread works on. The sync round
 * runs each family inside [run], so everything the incoming messages change ([FamilyStore]) and
 * every reply they send ([com.childsafety.engine.sync.FamilySync]) lands in that child's family,
 * not in the one the parent happens to look at. Outside a scope both use the selected child.
 *
 * A thread-local, not a parameter: FamilyActions handles a message synchronously on the sync
 * thread, and threading a family id through its ~40 call sites would be the larger change.
 */
object HouseholdScope {
    /** [slot] is the storage name ([com.childsafety.engine.core.sync.Household.slotOf]). */
    class Scope(val familyId: String, val slot: String)

    private val current = ThreadLocal<Scope?>()

    fun get(): Scope? = current.get()

    fun <T> run(scope: Scope, block: () -> T): T {
        val previous = current.get()
        current.set(scope)
        try {
            return block()
        } finally {
            current.set(previous)
        }
    }
}

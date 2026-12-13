package com.childsafety.engine.core.sync

/**
 * 2.18.0, parent phone: the families this phone belongs to, one per child, in the order they were
 * added (docs/PAIRING_PROTOCOL.md §3 "Several children"). The first one is the *primary* family:
 * it keeps the storage a single-child phone has always used (the family key, the state file and
 * the sync folder), so an existing pairing needs no migration. Every other family has storage
 * named after its id ([slotOf]). A child's phone only ever has the primary family.
 *
 * Pure: the app keeps the secrets and states, this decides order, selection and storage names.
 */
data class Household(val familyIds: List<String> = emptyList(), val selected: String? = null) {

    val primary: String? get() = familyIds.firstOrNull()

    /** The child the parent looks at; falls back to the primary family. */
    val active: String? get() = selected?.takeIf { it in familyIds } ?: primary

    val isFull: Boolean get() = familyIds.size >= MAX_CHILDREN

    /** Storage name of a family: [PRIMARY_SLOT] for the primary family, else the family id. */
    fun slotOf(familyId: String): String = if (familyId == primary) PRIMARY_SLOT else familyId

    /** Adds a child (idempotent) and selects it. Throws when the household is full. */
    fun add(familyId: String): Household {
        if (familyId in familyIds) return copy(selected = familyId)
        check(!isFull) { "at most $MAX_CHILDREN children" }
        return Household(familyIds + familyId, familyId)
    }

    fun select(familyId: String): Household = if (familyId in familyIds) copy(selected = familyId) else this

    /**
     * Removes a child. When it was the primary family the next one becomes primary and its storage
     * moves from its own name to [PRIMARY_SLOT]: [promotedBy] says which one.
     */
    fun remove(familyId: String): Household {
        val rest = familyIds - familyId
        val keep = selected?.takeIf { it != familyId && it in rest }
        return Household(rest, keep)
    }

    /** The family whose storage moves to [PRIMARY_SLOT] when [familyId] is removed, if any. */
    fun promotedBy(familyId: String): String? = if (familyId == primary) familyIds.getOrNull(1) else null

    companion object {
        /** Relay 1.14.0 `LIMITS.familiesPerParent`. */
        const val MAX_CHILDREN = 8
        const val PRIMARY_SLOT = ""

        /** A family id as a file or preference name (they are base64url already; this is a guard). */
        fun safeName(familyId: String): String = familyId.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }.joinToString("")
    }
}

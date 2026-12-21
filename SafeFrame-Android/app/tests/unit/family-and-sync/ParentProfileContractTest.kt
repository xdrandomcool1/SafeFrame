package com.childsafety.engine

import com.childsafety.engine.family.LocalDataWipe
import com.childsafety.engine.sync.ParentProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Local-only parent profile invariants; no Android framework or relay is needed. */
class ParentProfileContractTest {

    @Test fun blankNameCannotCompleteOnboarding() {
        assertFalse(ParentProfile.canComplete(ParentProfile.State(name = "", completed = false)))
        assertFalse(ParentProfile.canComplete(ParentProfile.State(name = "   ", completed = false)))
        assertTrue(ParentProfile.canComplete(ParentProfile.State(name = "Anya", completed = false)))
    }

    @Test fun fullWipeIncludesTheParentProfilePreferences() {
        assertTrue(LocalDataWipe.PREFERENCE_FILES.contains(ParentProfile.PREFS_FILE))
    }
}

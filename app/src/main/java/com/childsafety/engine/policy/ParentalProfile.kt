package com.childsafety.engine.policy

/**
 * Single unified strict parental safety profile.
 * Replaces separate age groups with one uncompromising, strict protection engine.
 */
data class ParentalProfile(
    val id: String,
    val name: String,
    val description: String,
    val rules: Map<SafetyCategory, CategoryRule>,
    val debouncePersistenceMs: Long = 400L
) {
    companion object {
        /**
         * Single Strict Protection Setting:
         * Comprehensive on-device filtering for all explicit content, nudity, violence, and dangerous visual content.
         */
        val STRICT = ParentalProfile(
            id = "profile_strict",
            name = "Szigorú védelem",
            description = "Maximális védelem. 100%-os tömör fekete kitakarás minden felnőtt, meztelenségi és veszélyes tartalomra.",
            rules = mapOf(
                SafetyCategory.EXPLICIT_SEXUAL to CategoryRule(SafetyCategory.EXPLICIT_SEXUAL, 0.30f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 50),
                SafetyCategory.NUDITY to CategoryRule(SafetyCategory.NUDITY, 0.32f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 50),
                SafetyCategory.GORE to CategoryRule(SafetyCategory.GORE, 0.30f, MaskAction.BLOCK_FULLSCREEN),
                SafetyCategory.VIOLENCE to CategoryRule(SafetyCategory.VIOLENCE, 0.35f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 40),
                SafetyCategory.SELF_HARM to CategoryRule(SafetyCategory.SELF_HARM, 0.25f, MaskAction.BLOCK_FULLSCREEN),
                SafetyCategory.DRUGS to CategoryRule(SafetyCategory.DRUGS, 0.35f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 40),
                SafetyCategory.WEAPONS to CategoryRule(SafetyCategory.WEAPONS, 0.35f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 40),
                SafetyCategory.GAMBLING to CategoryRule(SafetyCategory.GAMBLING, 0.35f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 40),
                SafetyCategory.DANGEROUS_ACTIVITIES to CategoryRule(SafetyCategory.DANGEROUS_ACTIVITIES, 0.35f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 40)
            ),
            debouncePersistenceMs = 400L
        )

        fun defaultStrictProfile(): ParentalProfile = STRICT

        val DEFAULT = STRICT
        val CHILD = STRICT
        val YOUNG_CHILD = STRICT
        val TEENAGER = STRICT

        val ALL_PROFILES = listOf(STRICT)
    }
}

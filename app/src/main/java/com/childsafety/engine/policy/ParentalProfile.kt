package com.childsafety.engine.policy

/**
 * Predefined and customizable parental safety profiles.
 */
data class ParentalProfile(
    val id: String,
    val name: String,
    val description: String,
    val rules: Map<SafetyCategory, CategoryRule>,
    val debouncePersistenceMs: Long = 350L // Prevents visual flickering during scrolling
) {
    companion object {
        /**
         * Strict profile for young children (ages 3–7): All adult/violent/unsafe visual content masked.
         */
        val YOUNG_CHILD = ParentalProfile(
            id = "profile_young_child",
            name = "Young Child (3-7 yrs)",
            description = "Maximum protection. Aggressive masking of all violence, nudity, weapons, and scary content.",
            rules = mapOf(
                SafetyCategory.EXPLICIT_SEXUAL to CategoryRule(SafetyCategory.EXPLICIT_SEXUAL, 0.12f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.NUDITY to CategoryRule(SafetyCategory.NUDITY, 0.12f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.GORE to CategoryRule(SafetyCategory.GORE, 0.20f, MaskAction.BLOCK_FULLSCREEN),
                SafetyCategory.VIOLENCE to CategoryRule(SafetyCategory.VIOLENCE, 0.40f, MaskAction.MASK_BLUR),
                SafetyCategory.SELF_HARM to CategoryRule(SafetyCategory.SELF_HARM, 0.25f, MaskAction.BLOCK_FULLSCREEN),
                SafetyCategory.DRUGS to CategoryRule(SafetyCategory.DRUGS, 0.40f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.WEAPONS to CategoryRule(SafetyCategory.WEAPONS, 0.45f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.GAMBLING to CategoryRule(SafetyCategory.GAMBLING, 0.45f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.DANGEROUS_ACTIVITIES to CategoryRule(SafetyCategory.DANGEROUS_ACTIVITIES, 0.40f, MaskAction.MASK_BLUR)
            ),
            debouncePersistenceMs = 450L
        )

        /**
         * Balanced profile for children (ages 8–12).
         */
        val CHILD = ParentalProfile(
            id = "profile_child",
            name = "Child (8-12 yrs)",
            description = "Blocks sexual content, severe gore, drugs, self-harm, and weapons. Allows mild cartoon violence.",
            rules = mapOf(
                SafetyCategory.EXPLICIT_SEXUAL to CategoryRule(SafetyCategory.EXPLICIT_SEXUAL, 0.13f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 30),
                SafetyCategory.NUDITY to CategoryRule(SafetyCategory.NUDITY, 0.13f, MaskAction.MASK_SOLID_SHIELD, paddingPx = 30),
                SafetyCategory.GORE to CategoryRule(SafetyCategory.GORE, 0.30f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.VIOLENCE to CategoryRule(SafetyCategory.VIOLENCE, 0.60f, MaskAction.MASK_BLUR),
                SafetyCategory.SELF_HARM to CategoryRule(SafetyCategory.SELF_HARM, 0.30f, MaskAction.BLOCK_FULLSCREEN),
                SafetyCategory.DRUGS to CategoryRule(SafetyCategory.DRUGS, 0.50f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.WEAPONS to CategoryRule(SafetyCategory.WEAPONS, 0.60f, MaskAction.MASK_BLUR),
                SafetyCategory.GAMBLING to CategoryRule(SafetyCategory.GAMBLING, 0.55f, MaskAction.MASK_BLUR),
                SafetyCategory.DANGEROUS_ACTIVITIES to CategoryRule(SafetyCategory.DANGEROUS_ACTIVITIES, 0.55f, MaskAction.MASK_BLUR)
            ),
            debouncePersistenceMs = 350L
        )

        /**
         * Permissive profile for teenagers (ages 13–17): Focuses on explicit pornography, self-harm, and hard drugs.
         */
        val TEENAGER = ParentalProfile(
            id = "profile_teen",
            name = "Teenager (13-17 yrs)",
            description = "Guards against extreme explicit material, hard gore, and self-harm. Permits general content.",
            rules = mapOf(
                SafetyCategory.EXPLICIT_SEXUAL to CategoryRule(SafetyCategory.EXPLICIT_SEXUAL, 0.35f, MaskAction.MASK_BLUR),
                SafetyCategory.NUDITY to CategoryRule(SafetyCategory.NUDITY, 0.45f, MaskAction.MASK_BLUR),
                SafetyCategory.GORE to CategoryRule(SafetyCategory.GORE, 0.50f, MaskAction.MASK_BLUR),
                SafetyCategory.VIOLENCE to CategoryRule(SafetyCategory.VIOLENCE, 0.85f, MaskAction.ALLOW),
                SafetyCategory.SELF_HARM to CategoryRule(SafetyCategory.SELF_HARM, 0.40f, MaskAction.MASK_SOLID_SHIELD),
                SafetyCategory.DRUGS to CategoryRule(SafetyCategory.DRUGS, 0.70f, MaskAction.MASK_BLUR),
                SafetyCategory.WEAPONS to CategoryRule(SafetyCategory.WEAPONS, 0.85f, MaskAction.ALLOW),
                SafetyCategory.GAMBLING to CategoryRule(SafetyCategory.GAMBLING, 0.75f, MaskAction.ALLOW),
                SafetyCategory.DANGEROUS_ACTIVITIES to CategoryRule(SafetyCategory.DANGEROUS_ACTIVITIES, 0.80f, MaskAction.ALLOW)
            ),
            debouncePersistenceMs = 250L
        )

        val ALL_PROFILES = listOf(YOUNG_CHILD, CHILD, TEENAGER)
    }
}

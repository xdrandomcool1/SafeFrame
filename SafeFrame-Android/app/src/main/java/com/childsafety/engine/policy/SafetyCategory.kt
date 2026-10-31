package com.childsafety.engine.policy

/**
 * Standard content safety categories identified by the AI cascade.
 */
enum class SafetyCategory(val displayName: String, val defaultSevere: Boolean) {
    EXPLICIT_SEXUAL("Explicit / Sexual Content", true),
    NUDITY("Nudity", true),
    GORE("Gore / Blood / Mutilation", true),
    VIOLENCE("Violence / Aggression", false),
    SELF_HARM("Self-Harm / Suicide Visuals", true),
    DRUGS("Illicit Drugs / Paraphernalia", false),
    WEAPONS("Firearms / Lethal Weapons", false),
    GAMBLING("Gambling / Casinos", false),
    DANGEROUS_ACTIVITIES("Dangerous Stunts / Poisoning", false),
    SAFE("Safe Content", false);

    companion object {
        fun fromModelIndex(index: Int): SafetyCategory {
            return entries.getOrNull(index) ?: SAFE
        }
    }
}

/**
 * Action executed when a category threshold is breached.
 */
enum class MaskAction {
    ALLOW,
    WARNING_BORDER,
    MASK_BLUR,
    MASK_SOLID_SHIELD,
    BLOCK_FULLSCREEN
}

/**
 * Policy rule applied for an individual category.
 */
data class CategoryRule(
    val category: SafetyCategory,
    val threshold: Float, // Confidence threshold (0.0 to 1.0)
    val action: MaskAction,
    val paddingPx: Int = 24 // Expansion padding around bounding box
)

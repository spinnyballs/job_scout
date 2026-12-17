package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile

/**
 * The profile with the starter sample's contact details blanked, so they show as empty
 * fields and never end up on a CV or in an AI prompt as if they were real.
 */
fun CandidateProfile.withoutSampleDetails(): CandidateProfile = copy(
    fullName = fullName.unlessSample("Your Name"),
    phone = phone.unlessSample("+64 21 000 0000"),
    email = email.unlessSample("you@example.com"),
    linkedin = linkedin.unlessSample("linkedin.com/in/your-profile")
)

private fun String.unlessSample(sample: String) = if (trim().equals(sample, ignoreCase = true)) "" else this

/** Stops before a CV or cover letter is made without a name on it. */
fun CandidateProfile.requireName() {
    check(fullName.isNotBlank()) { "add your full name in You > CV profile first" }
}

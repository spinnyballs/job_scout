package com.jobscout.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jobscout.android.domain.sampleEntries
import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.ExperienceItem
import com.jobscout.android.model.ProfileAuditSuggestions
import com.jobscout.android.model.ProjectItem
import java.util.UUID

@Composable
fun ProfileScreen(
    profile: CandidateProfile,
    auditSuggestions: ProfileAuditSuggestions?,
    onSaveProfile: (CandidateProfile) -> Unit,
    onDeleteFromProfile: (CandidateProfile, String) -> Unit,
    onRunAiAudit: () -> Unit,
    generalCvBuilding: Boolean,
    onOpenGeneralCv: (share: Boolean) -> Unit
) {
    var fullName by rememberSaveable(profile) { mutableStateOf(profile.fullName) }
    var phone by rememberSaveable(profile) { mutableStateOf(profile.phone) }
    var email by rememberSaveable(profile) { mutableStateOf(profile.email) }
    var linkedin by rememberSaveable(profile) { mutableStateOf(profile.linkedin) }
    var website by rememberSaveable(profile) { mutableStateOf(profile.website) }
    var headline by rememberSaveable(profile) { mutableStateOf(profile.headline) }
    var baseSummary by rememberSaveable(profile) { mutableStateOf(profile.baseSummary) }
    var location by rememberSaveable(profile) { mutableStateOf(profile.location) }
    var workRights by rememberSaveable(profile) { mutableStateOf(profile.workRights) }
    var languages by rememberSaveable(profile) { mutableStateOf(profile.languages) }

    var editingProject by remember { mutableStateOf<Pair<Int?, ProjectItem>?>(null) }
    var editingSkillCat by remember { mutableStateOf<Pair<String?, String>?>(null) }
    var editingEdu by remember { mutableStateOf<Pair<Int?, Map<String, String>>?>(null) }
    var editingOtherProjects by remember { mutableStateOf(false) }
    var editingExp by remember { mutableStateOf<Pair<Int?, ExperienceItem>?>(null) }

    val bioDirty = fullName.trim() != profile.fullName.trim() ||
        phone.trim() != profile.phone.trim() ||
        email.trim() != profile.email.trim() ||
        linkedin.trim() != profile.linkedin.trim() ||
        website.trim() != profile.website.trim() ||
        headline.trim() != profile.headline.trim() ||
        baseSummary.trim() != profile.baseSummary.trim() ||
        location.trim() != profile.location.trim() ||
        workRights.trim() != profile.workRights.trim() ||
        languages.trim() != profile.languages.trim()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GeneralCvCard(profile, unsavedEdits = bioDirty, building = generalCvBuilding, onOpen = onOpenGeneralCv)

        // 1. AI Profile Suggestions ("What did I miss?")
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("AI Profile Check", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Check what skills, tools, or bio points you might have missed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(onClick = onRunAiAudit) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Check")
                    }
                }

                auditSuggestions?.let { audit ->
                    HorizontalDivider()
                    if (audit.overallFeedback.isNotBlank()) {
                        Text(audit.overallFeedback, style = MaterialTheme.typography.bodySmall)
                    }
                    if (audit.missingSkillsFromProjects.isNotEmpty()) {
                        Text("Missing from Skills (found in your projects/work):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        audit.missingSkillsFromProjects.forEach { sk ->
                            val alreadyAdded = profile.skills.values.flatten().any { it.equals(sk.trim(), ignoreCase = true) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("• $sk", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(
                                    enabled = !alreadyAdded,
                                    onClick = {
                                        val firstCat = profile.skills.keys.firstOrNull() ?: "Technical Skills"
                                        val curList = profile.skills[firstCat] ?: emptyList()
                                        val updatedSkills = profile.skills.toMutableMap().apply {
                                            put(firstCat, curList + sk.trim())
                                        }
                                        onSaveProfile(profile.copy(skills = updatedSkills))
                                    }
                                ) {
                                    Text(if (alreadyAdded) "Added ✓" else "+ Add")
                                }
                            }
                        }
                    }
                    if (audit.marketGapSuggestions.isNotEmpty()) {
                        Text("Common in Target Jobs (add only if you have them):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        audit.marketGapSuggestions.forEach { g ->
                            val alreadyAdded = profile.skills.values.flatten().any { it.equals(g.trim(), ignoreCase = true) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("• $g", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(
                                    enabled = !alreadyAdded,
                                    onClick = {
                                        val firstCat = profile.skills.keys.firstOrNull() ?: "Technical Skills"
                                        val curList = profile.skills[firstCat] ?: emptyList()
                                        val updatedSkills = profile.skills.toMutableMap().apply {
                                            put(firstCat, curList + g.trim())
                                        }
                                        onSaveProfile(profile.copy(skills = updatedSkills))
                                    }
                                ) {
                                    Text(if (alreadyAdded) "Added ✓" else "+ Add")
                                }
                            }
                        }
                    }
                    if (audit.bulletImprovements.isNotEmpty()) {
                        Text("Bullet Improvements:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        audit.bulletImprovements.forEach { b ->
                            Text("• $b", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (audit.suggestedBioTweak.isNotBlank()) {
                        Text("Suggested Bio:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Text(audit.suggestedBioTweak, style = MaterialTheme.typography.bodySmall)
                        val bioApplied = profile.baseSummary.trim() == audit.suggestedBioTweak.trim()
                        OutlinedButton(
                            enabled = !bioApplied,
                            onClick = {
                                baseSummary = audit.suggestedBioTweak
                                onSaveProfile(profile.copy(baseSummary = audit.suggestedBioTweak))
                            }
                        ) {
                            Text(if (bioApplied) "Applied ✓" else "Apply Suggested Bio")
                        }
                    }
                }
            }
        }

        // 2. Bio & Header
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Name, contact & bio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = fullName,
                    onValueChange = { fullName = it },
                    label = { Text("Full name") },
                    supportingText = if (fullName.isBlank()) {
                        { Text("Needed before a CV or cover letter can be made") }
                    } else null,
                    isError = fullName.isBlank(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Phone") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = linkedin,
                    onValueChange = { linkedin = it },
                    label = { Text("LinkedIn (optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = website,
                    onValueChange = { website = it },
                    label = { Text("Personal website (optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = headline,
                    onValueChange = { headline = it },
                    label = { Text("Headline") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseSummary,
                    onValueChange = { baseSummary = it },
                    label = { Text("Bio / Base Summary") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Location") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = workRights,
                    onValueChange = { workRights = it },
                    label = { Text("Work Rights") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = languages,
                    onValueChange = { languages = it },
                    label = { Text("Languages") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Button(
                    onClick = {
                        onSaveProfile(
                            profile.copy(
                                fullName = fullName.trim(),
                                phone = phone.trim(),
                                email = email.trim(),
                                linkedin = linkedin.trim(),
                                website = website.trim(),
                                headline = headline.trim(),
                                baseSummary = baseSummary.trim(),
                                location = location.trim(),
                                workRights = workRights.trim(),
                                languages = languages.trim()
                            )
                        )
                    },
                    enabled = bioDirty,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (bioDirty) "Save" else "Saved ✓")
                }
            }
        }

        // 3. Projects (with Tools & Skills tags)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Projects (${profile.projects.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FilledTonalButton(onClick = {
                        editingProject = null to ProjectItem(
                            id = "proj_${UUID.randomUUID().toString().take(6)}",
                            name = "",
                            tags = emptyList(),
                            bullets = emptyList()
                        )
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Project")
                    }
                }
                profile.projects.forEachIndexed { idx, proj ->
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(proj.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            if (proj.tags.isNotEmpty()) {
                                Text(
                                    "Tools/Skills: ${proj.tags.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            proj.bullets.forEach { b ->
                                Text("• $b", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        IconButton(onClick = { editingProject = idx to proj }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Project")
                        }
                        IconButton(onClick = {
                            onDeleteFromProfile(
                                profile.copy(projects = profile.projects.filterIndexed { i, _ -> i != idx }),
                                "Deleted project \"${proj.name}\""
                            )
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Project")
                        }
                    }
                }
                HorizontalDivider()
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Other projects", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            profile.additionalProjects.joinToString(" · ").ifBlank { "None. These are listed by name at the end of your CV's projects." },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    IconButton(onClick = { editingOtherProjects = true }) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit other projects")
                    }
                }
            }
        }

        // 4. Skills by Category
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Skills (${profile.skills.size} categories)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FilledTonalButton(onClick = { editingSkillCat = null to "" }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Category")
                    }
                }
                profile.skills.forEach { (cat, items) ->
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cat, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(items.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { editingSkillCat = cat to items.joinToString(", ") }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Skills")
                        }
                        IconButton(onClick = {
                            val updated = profile.skills.toMutableMap().apply { remove(cat) }
                            onDeleteFromProfile(profile.copy(skills = updated), "Deleted skill group \"$cat\"")
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Category")
                        }
                    }
                }
            }
        }

        // 5. Work Experience
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Work Experience (${profile.experiences.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FilledTonalButton(onClick = {
                        editingExp = null to ExperienceItem(
                            id = "exp_${UUID.randomUUID().toString().take(6)}",
                            role = "",
                            company = "",
                            location = "Auckland",
                            dates = "",
                            tags = emptyList(),
                            bullets = emptyList()
                        )
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Role")
                    }
                }
                profile.experiences.forEachIndexed { idx, exp ->
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${exp.role} — ${exp.company}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("${exp.dates} · ${exp.location}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            exp.bullets.forEach { b ->
                                Text("• $b", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        IconButton(onClick = { editingExp = idx to exp }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Role")
                        }
                        IconButton(onClick = {
                            onDeleteFromProfile(
                                profile.copy(experiences = profile.experiences.filterIndexed { i, _ -> i != idx }),
                                "Deleted role \"${exp.role}\""
                            )
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Role")
                        }
                    }
                }
            }
        }

        // 6. Education
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Education (${profile.education.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FilledTonalButton(onClick = { editingEdu = null to emptyMap() }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add education")
                    }
                }
                profile.education.forEachIndexed { idx, ed ->
                    HorizontalDivider()
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${ed["degree"].orEmpty()} — ${ed["institution"].orEmpty()}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(ed["dates"].orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            ed["details"]?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        IconButton(onClick = { editingEdu = idx to ed }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit education")
                        }
                        IconButton(onClick = {
                            onDeleteFromProfile(
                                profile.copy(education = profile.education.filterIndexed { i, _ -> i != idx }),
                                "Deleted \"${ed["degree"].orEmpty()}\""
                            )
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete education")
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    editingProject?.let { (index, item) ->
        var name by remember { mutableStateOf(item.name) }
        var tagsStr by remember { mutableStateOf(item.tags.joinToString(", ")) }
        var bulletsStr by remember { mutableStateOf(item.bullets.joinToString("\n")) }

        AlertDialog(
            onDismissRequest = { editingProject = null },
            title = { Text(if (index == null) "Add Project" else "Edit Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Project Name") })
                    OutlinedTextField(
                        value = tagsStr,
                        onValueChange = { tagsStr = it },
                        label = { Text("Tools & Skills Used (comma-separated)") },
                        placeholder = { Text("esp32, altium, c++, calibration") }
                    )
                    OutlinedTextField(
                        value = bulletsStr,
                        onValueChange = { bulletsStr = it },
                        label = { Text("Bullets (one per line)") },
                        minLines = 3
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank()) {
                        val updatedItem = item.copy(
                            name = name.trim(),
                            tags = tagsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                            bullets = bulletsStr.lines().map { it.trim().removePrefix("•").trim() }.filter { it.isNotEmpty() }
                        )
                        val newList = if (index == null) {
                            profile.projects + updatedItem
                        } else {
                            profile.projects.mapIndexed { i, p -> if (i == index) updatedItem else p }
                        }
                        onSaveProfile(profile.copy(projects = newList))
                        editingProject = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingProject = null }) { Text("Cancel") } }
        )
    }

    editingSkillCat?.let { (origCat, origItems) ->
        var catName by remember { mutableStateOf(origCat ?: "") }
        var itemsStr by remember { mutableStateOf(origItems) }

        AlertDialog(
            onDismissRequest = { editingSkillCat = null },
            title = { Text(if (origCat == null) "Add Skill Category" else "Edit Skill Category") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = catName, onValueChange = { catName = it }, label = { Text("Category Name") }, singleLine = true)
                    OutlinedTextField(
                        value = itemsStr,
                        onValueChange = { itemsStr = it },
                        label = { Text("Skills (comma-separated)") },
                        minLines = 3
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cleanCat = catName.trim()
                    if (cleanCat.isNotEmpty()) {
                        val list = itemsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        val updatedMap = profile.skills.toMutableMap().apply {
                            if (origCat != null && origCat != cleanCat) remove(origCat)
                            put(cleanCat, list)
                        }
                        onSaveProfile(profile.copy(skills = updatedMap))
                        editingSkillCat = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingSkillCat = null }) { Text("Cancel") } }
        )
    }

    if (editingOtherProjects) {
        var names by remember { mutableStateOf(profile.additionalProjects.joinToString("\n")) }
        AlertDialog(
            onDismissRequest = { editingOtherProjects = false },
            title = { Text("Other projects") },
            text = {
                OutlinedTextField(value = names, onValueChange = { names = it }, label = { Text("Project names (one per line)") }, minLines = 3)
            },
            confirmButton = {
                Button(onClick = {
                    onSaveProfile(profile.copy(additionalProjects = names.lines().map { it.trim() }.filter { it.isNotEmpty() }))
                    editingOtherProjects = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingOtherProjects = false }) { Text("Cancel") } }
        )
    }

    editingEdu?.let { (index, ed) ->
        var degree by remember { mutableStateOf(ed["degree"].orEmpty()) }
        var institution by remember { mutableStateOf(ed["institution"].orEmpty()) }
        var dates by remember { mutableStateOf(ed["dates"].orEmpty()) }
        var details by remember { mutableStateOf(ed["details"].orEmpty()) }

        AlertDialog(
            onDismissRequest = { editingEdu = null },
            title = { Text(if (index == null) "Add education" else "Edit education") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = degree, onValueChange = { degree = it }, label = { Text("Degree or qualification") })
                    OutlinedTextField(value = institution, onValueChange = { institution = it }, label = { Text("University or school") }, singleLine = true)
                    OutlinedTextField(value = dates, onValueChange = { dates = it }, label = { Text("Dates") }, singleLine = true)
                    OutlinedTextField(value = details, onValueChange = { details = it }, label = { Text("Details (optional)") })
                }
            },
            confirmButton = {
                Button(
                    enabled = degree.isNotBlank() && institution.isNotBlank(),
                    onClick = {
                        val updated = ed + mapOf(
                            "degree" to degree.trim(),
                            "institution" to institution.trim(),
                            "dates" to dates.trim(),
                            "details" to details.trim()
                        )
                        val newList = if (index == null) {
                            profile.education + updated
                        } else {
                            profile.education.mapIndexed { i, e -> if (i == index) updated else e }
                        }
                        onSaveProfile(profile.copy(education = newList))
                        editingEdu = null
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingEdu = null }) { Text("Cancel") } }
        )
    }

    editingExp?.let { (index, exp) ->
        var role by remember { mutableStateOf(exp.role) }
        var company by remember { mutableStateOf(exp.company) }
        var dates by remember { mutableStateOf(exp.dates) }
        var loc by remember { mutableStateOf(exp.location) }
        var bulletsStr by remember { mutableStateOf(exp.bullets.joinToString("\n")) }

        AlertDialog(
            onDismissRequest = { editingExp = null },
            title = { Text(if (index == null) "Add Experience" else "Edit Experience") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = role, onValueChange = { role = it }, label = { Text("Role") }, singleLine = true)
                    OutlinedTextField(value = company, onValueChange = { company = it }, label = { Text("Company") }, singleLine = true)
                    OutlinedTextField(value = dates, onValueChange = { dates = it }, label = { Text("Dates") }, singleLine = true)
                    OutlinedTextField(value = loc, onValueChange = { loc = it }, label = { Text("Location") }, singleLine = true)
                    OutlinedTextField(value = bulletsStr, onValueChange = { bulletsStr = it }, label = { Text("Bullets (one per line)") }, minLines = 3)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (role.isNotBlank() && company.isNotBlank()) {
                        val updated = exp.copy(
                            role = role.trim(),
                            company = company.trim(),
                            dates = dates.trim(),
                            location = loc.trim(),
                            bullets = bulletsStr.lines().map { it.trim().removePrefix("•").trim() }.filter { it.isNotEmpty() }
                        )
                        val newList = if (index == null) {
                            profile.experiences + updated
                        } else {
                            profile.experiences.mapIndexed { i, e -> if (i == index) updated else e }
                        }
                        onSaveProfile(profile.copy(experiences = newList))
                        editingExp = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingExp = null }) { Text("Cancel") } }
        )
    }
}

/** A CV for no particular job, ready to open or hand to someone. */
@Composable
private fun GeneralCvCard(
    profile: CandidateProfile,
    unsavedEdits: Boolean,
    building: Boolean,
    onOpen: (share: Boolean) -> Unit
) {
    val hasName = profile.fullName.isNotBlank()
    val sampleEntries = profile.sampleEntries()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("General CV", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "A PDF of your whole profile, not aimed at one job. Always up to date with what you've saved here, with no AI call. A copy goes to Downloads/JobScout.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val warning = when {
                !hasName -> "Add and save your full name below first."
                sampleEntries.isNotEmpty() -> "Still has sample entries: ${sampleEntries.joinToString(", ")}. Edit or delete them before you hand it out."
                unsavedEdits -> "Save your changes below to include them."
                else -> null
            }
            warning?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { onOpen(false) }, enabled = hasName && !building) {
                    Text(if (building) "Making PDF…" else "Open")
                }
                OutlinedButton(onClick = { onOpen(true) }, enabled = hasName && !building) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Share")
                }
            }
        }
    }
}

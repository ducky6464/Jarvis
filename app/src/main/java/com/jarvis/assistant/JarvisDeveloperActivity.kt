package com.jarvis.assistant

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

class JarvisDeveloperActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF54D6FF),
                onPrimary = Color(0xFF04131B),
                background = Color(0xFF080D14),
                surface = Color(0xFF121E2B),
                onSurface = Color.White,
                onSurfaceVariant = Color(0xFFB6C5D0)
            )) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF080D14)) {
                    JarvisDeveloperStudio(api = JarvisDeveloperApi(applicationContext), onClose = { finish() })
                }
            }
        }
    }
}

@Composable
private fun JarvisDeveloperStudio(api: JarvisDeveloperApi, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var githubToken by remember { mutableStateOf("") }
    var cloudflareToken by remember { mutableStateOf("") }
    var cloudflareAccountId by remember { mutableStateOf(api.cloudflareAccountId().orEmpty()) }
    var githubStatus by remember { mutableStateOf(if (api.isGitHubConnected()) "Saved token found. Verify the connection." else "Not connected") }
    var cloudflareStatus by remember { mutableStateOf(if (api.isCloudflareConnected()) "Saved token found. Verify the connection." else "Not connected") }
    var githubUser by remember { mutableStateOf("") }
    var repos by remember { mutableStateOf<List<JarvisDevRepo>>(emptyList()) }
    var repoMenu by remember { mutableStateOf(false) }
    var selectedRepo by remember { mutableStateOf<JarvisDevRepo?>(null) }
    var cloudflareOverview by remember { mutableStateOf<JarvisCloudflareOverview?>(null) }
    var newRepoName by remember { mutableStateOf("") }
    var newRepoDescription by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<JarvisDevChanges?>(null) }
    var previewRepo by remember { mutableStateOf<JarvisDevRepo?>(null) }
    var committedBranch by remember { mutableStateOf("") }
    var committedUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }

    fun runTask(label: String, action: suspend () -> Unit) {
        if (busy.isNotBlank()) return
        scope.launch {
            busy = label
            message = ""
            isError = false
            try {
                action()
            } catch (error: Exception) {
                message = error.message?.take(500) ?: "Something went wrong. Check the connection and try again."
                isError = true
            } finally {
                busy = ""
            }
        }
    }

    val accent = Color(0xFF54D6FF)
    val muted = Color(0xFFB6C5D0)
    val panel = Color(0xFF121E2B)

    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(modifier = Modifier.weight(1f)) {
                Text("JARVIS DEVELOPER STUDIO", color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("Build real projects with your connected accounts.", color = muted, fontSize = 12.sp)
            }
            OutlinedButton(onClick = onClose) { Text("Close") }
        }

        if (message.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = if (isError) Color(0xFF3A2025) else Color(0xFF153329))) {
                Text(message, color = Color.White, modifier = Modifier.padding(12.dp))
            }
        }
        if (busy.isNotBlank()) Text(busy, color = accent, fontWeight = FontWeight.SemiBold)

        SectionCard("1. CONNECT YOUR ACCOUNTS", panel) {
            Text("GitHub", color = Color.White, fontWeight = FontWeight.Bold)
            Text(githubStatus, color = if (githubUser.isNotBlank()) Color(0xFF8DEFC2) else muted, fontSize = 12.sp)
            OutlinedTextField(
                value = githubToken, onValueChange = { githubToken = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("GitHub personal access token") },
                placeholder = { Text("github_pat_…") },
                visualTransformation = PasswordVisualTransformation()
            )
            Text(
                "Use a fine-grained token restricted to the repositories JARVIS should edit. Give Contents read/write and Metadata read-only. The token is encrypted on this phone and is never sent to the AI model.",
                color = muted, fontSize = 11.sp
            )
            OutlinedButton(
                onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/personal-access-tokens/new"))) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open GitHub token settings") }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        runTask("Verifying GitHub…") {
                            if (githubToken.isNotBlank()) {
                                api.saveGitHubToken(githubToken)
                                githubToken = ""
                            }
                            val login = api.verifyGitHub()
                            val loaded = api.listRepositories()
                            githubUser = login
                            repos = loaded
                            if (selectedRepo == null) selectedRepo = loaded.firstOrNull()
                            githubStatus = "Connected as @$login"
                            message = "GitHub connected. Found ${loaded.size} accessible repositories."
                        }
                    },
                    enabled = busy.isBlank() && (githubToken.isNotBlank() || api.isGitHubConnected()),
                    modifier = Modifier.weight(1f)
                ) { Text("Connect / Verify") }
                OutlinedButton(
                    onClick = {
                        api.disconnectGitHub()
                        githubToken = ""
                        githubUser = ""
                        repos = emptyList()
                        selectedRepo = null
                        preview = null
                        githubStatus = "Not connected"
                        message = "GitHub disconnected. The saved token was removed."
                        isError = false
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Disconnect") }
            }

            Spacer(Modifier.height(6.dp))
            Text("Cloudflare", color = Color.White, fontWeight = FontWeight.Bold)
            Text(cloudflareStatus, color = if (cloudflareOverview != null) Color(0xFF8DEFC2) else muted, fontSize = 12.sp)
            OutlinedTextField(
                value = cloudflareAccountId,
                onValueChange = { cloudflareAccountId = it.trim().take(32) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Cloudflare Account ID") },
                placeholder = { Text("32-character account ID") }
            )
            OutlinedTextField(
                value = cloudflareToken, onValueChange = { cloudflareToken = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Cloudflare account API token") },
                visualTransformation = PasswordVisualTransformation()
            )
            Text(
                "Create an account-scoped API token for this account. For read-only browsing, grant Pages Metadata Read (or Pages Read) and Workers Scripts Read (or Workers Content Read-Only). JARVIS asks for no deployment permissions in this version. Find the Account ID on your Cloudflare account overview page.",
                color = muted, fontSize = 11.sp
            )
            OutlinedButton(
                onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dash.cloudflare.com/"))) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open Cloudflare dashboard") }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        runTask("Verifying Cloudflare…") {
                            if (cloudflareToken.isNotBlank()) {
                                api.saveCloudflareToken(cloudflareToken)
                                cloudflareToken = ""
                            }
                            val overview = api.verifyCloudflare(cloudflareAccountId)
                            cloudflareOverview = overview
                            cloudflareStatus = "Connected • ${overview.accounts.size} account(s)"
                            message = "Cloudflare connected. Found ${overview.pagesProjects.size} Pages project(s) and ${overview.workers.size} Worker(s) in the selected account."
                        }
                    },
                    enabled = busy.isBlank() && cloudflareAccountId.length == 32 && (cloudflareToken.isNotBlank() || api.isCloudflareConnected()), modifier = Modifier.weight(1f)
                ) { Text("Connect / Verify") }
                OutlinedButton(
                    onClick = {
                        api.disconnectCloudflare()
                        cloudflareToken = ""
                        cloudflareAccountId = ""
                        cloudflareOverview = null
                        cloudflareStatus = "Not connected"
                        message = "Cloudflare disconnected. The saved token was removed."
                        isError = false
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Disconnect") }
            }
            cloudflareOverview?.let { overview ->
                Text("Accounts", color = accent, fontWeight = FontWeight.SemiBold)
                overview.accounts.forEach { Text("• ${it.name}", color = muted, fontSize = 12.sp) }
                Text("Pages projects: ${overview.pagesProjects.joinToString().ifBlank { "None found" }}", color = muted, fontSize = 12.sp)
                Text("Workers: ${overview.workers.joinToString().ifBlank { "None found" }}", color = muted, fontSize = 12.sp)
            }
        }

        SectionCard("2. CHOOSE A GITHUB PROJECT", panel) {
            Text("JARVIS reads a small set of project files (up to about 12,000 characters) and sends that source plus your task to xKiro through the JARVIS backend for code generation. Your GitHub and Cloudflare access tokens are never sent to the AI model.", color = muted, fontSize = 12.sp)
            OutlinedButton(onClick = { repoMenu = true }, modifier = Modifier.fillMaxWidth(), enabled = repos.isNotEmpty()) {
                Text(selectedRepo?.let { "Repository: ${it.fullName}" } ?: "Verify GitHub to load repositories")
            }
            DropdownMenu(expanded = repoMenu, onDismissRequest = { repoMenu = false }) {
                repos.forEach { repo ->
                    DropdownMenuItem(
                        text = { Text(repo.fullName + if (repo.isPrivate) " • private" else " • public") },
                        onClick = {
                            selectedRepo = repo
                            preview = null
                            previewRepo = null
                            committedBranch = ""
                            committedUrl = ""
                            repoMenu = false
                        }
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    runTask("Refreshing repositories…") {
                        val login = api.verifyGitHub()
                        val loaded = api.listRepositories()
                        githubUser = login
                        repos = loaded
                        selectedRepo = loaded.firstOrNull { it.fullName == selectedRepo?.fullName } ?: loaded.firstOrNull()
                        githubStatus = "Connected as @$login"
                        message = "Repository list refreshed."
                    }
                },
                enabled = busy.isBlank() && api.isGitHubConnected(), modifier = Modifier.fillMaxWidth()
            ) { Text("Refresh repositories") }

            Spacer(Modifier.height(4.dp))
            Text("Create a new private repository", color = Color.White, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = newRepoName, onValueChange = { newRepoName = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("New repository name") })
            OutlinedTextField(value = newRepoDescription, onValueChange = { newRepoDescription = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Description (optional)") })
            OutlinedButton(
                onClick = {
                    runTask("Creating private repository…") {
                        val created = api.createPrivateRepository(newRepoName, newRepoDescription)
                        val loaded = api.listRepositories()
                        repos = loaded
                        selectedRepo = loaded.firstOrNull { it.fullName == created.fullName } ?: created
                        newRepoName = ""
                        newRepoDescription = ""
                        message = "Created ${created.fullName} as a private repository."
                    }
                },
                enabled = busy.isBlank() && api.isGitHubConnected() && newRepoName.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Create private repository") }
            Text("Repository creation may require broader GitHub account permissions than editing an existing repository.", color = muted, fontSize = 11.sp)
        }

        SectionCard("3. DESCRIBE WHAT TO BUILD", panel) {
            OutlinedTextField(
                value = task, onValueChange = { task = it },
                modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 7,
                label = { Text("Your project instructions") },
                placeholder = { Text("Example: Build a modern Minecraft server landing page with a dark theme, server status section, rules, staff cards, and a join button.") }
            )
            Button(
                onClick = {
                    val chosen = selectedRepo
                    if (chosen == null) {
                        message = "Connect GitHub and select a repository first."
                        isError = true
                    } else {
                        runTask("Reading the repository and generating code…") {
                            val context = api.inspectRepository(chosen.fullName)
                            val generated = api.generateChanges(task, context)
                            previewRepo = context.repository
                            preview = generated
                            committedBranch = ""
                            committedUrl = ""
                            message = "Generated ${generated.files.size} file(s). Review every file before committing."
                        }
                    }
                },
                enabled = busy.isBlank() && selectedRepo != null && task.trim().length >= 8,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Generate code with JARVIS AI") }
            Text("JARVIS uses the connected Qwen model for code generation. The first version generates up to five text files per request and does not run shell commands or install packages.", color = muted, fontSize = 11.sp)
        }

        preview?.let { changes ->
            SectionCard("4. REVIEW THE GENERATED CHANGES", panel) {
                Text(changes.summary, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("${changes.files.size} file(s) • Repository: ${previewRepo?.fullName.orEmpty()}", color = muted, fontSize = 12.sp)
                changes.files.forEach { file ->
                    Text(file.path, color = accent, fontWeight = FontWeight.Bold)
                    SelectionContainer {
                        Text(file.content, color = Color(0xFFE0E9F0), fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp, modifier = Modifier.fillMaxWidth()
                                .background(Color(0xFF080D14), RoundedCornerShape(8.dp)).padding(10.dp))
                    }
                }
                Text("Nothing is committed until you press the button below. Changes go to a new jarvis/ branch, never directly to the default branch.", color = muted, fontSize = 11.sp)
                Button(
                    onClick = {
                        val repo = previewRepo
                        if (repo == null) {
                            message = "The preview is missing its repository. Generate it again."
                            isError = true
                        } else {
                            runTask("Committing approved files to a new branch…") {
                                val result = api.commitToNewBranch(repo, changes, task)
                                committedBranch = result.first
                                committedUrl = result.second
                                message = "Committed to $committedBranch. The repository's default branch was not changed."
                            }
                        }
                    },
                    enabled = busy.isBlank() && committedBranch.isBlank(), modifier = Modifier.fillMaxWidth()
                ) { Text(if (committedBranch.isBlank()) "Approve & commit to new branch" else "Committed") }
                if (committedUrl.isNotBlank()) {
                    SelectionContainer { Text(committedUrl, color = Color(0xFF8DEFC2), fontSize = 12.sp) }
                }
            }
        }

        SectionCard("WHAT THIS VERSION CAN AND CANNOT DO", panel) {
            Text("Working now: connect and verify GitHub and Cloudflare tokens, list repositories and Cloudflare resources, create private GitHub repositories, inspect selected project files, generate a bounded code change with JARVIS AI, review it, and commit it to a new branch.", color = muted, fontSize = 12.sp)
            Text("Not included yet: automatic shell/build execution, automatic PR merging, direct Cloudflare Worker deployment, and one-click Pages setup. A Cloudflare Pages project already linked to the selected GitHub repository may build a preview when its branch rules allow it.", color = muted, fontSize = 12.sp)
            Text("Keep tokens private. Use least-privilege tokens and disconnect them from this screen when no longer needed.", color = Color(0xFFFFC36B), fontSize = 11.sp)
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SectionCard(title: String, background: Color, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = background)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Text(title, color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            content()
        }
    }
}

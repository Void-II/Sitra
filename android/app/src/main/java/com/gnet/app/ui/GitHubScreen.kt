package com.gnet.app.ui

import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.core.GitHubApi
import com.gnet.app.core.GitHubControl
import com.gnet.app.core.SealedBox
import com.gnet.app.data.AiStore
import com.gnet.app.data.GhAccount
import com.gnet.app.data.GitHubStore
import com.gnet.app.data.LogStore
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private sealed interface GhPage {
    data object Home : GhPage
    data class Repo(val full: String) : GhPage
    data class Files(val full: String, val path: String,
                     val ref: String) : GhPage
    data class FileView(val full: String, val path: String,
                        val ref: String) : GhPage
    data class Issues(val full: String, val pulls: Boolean) : GhPage
    data class Issue(val full: String, val number: Int,
                     val pull: Boolean) : GhPage
    data class Actions(val full: String) : GhPage
    data class Run(val full: String, val id: Long) : GhPage
    data class Vars(val full: String) : GhPage
    data class Releases(val full: String) : GhPage
    data class Branches(val full: String) : GhPage
    data class Commits(val full: String) : GhPage
    data class User(val login: String) : GhPage
}

private const val GH_INFO =
    "Full GitHub control with a personal access token. Create one " +
    "at github.com -> Settings -> Developer settings -> Personal " +
    "access tokens. Fine-grained: select repositories, grant " +
    "Contents, Issues, Pull requests, Actions, Variables, Secrets, " +
    "Administration (rename/delete) read/write. Classic: repo + " +
    "workflow scopes. Tokens are stored encrypted on this device " +
    "and never logged. Use Sitra on routes calls through the " +
    "relay and selected outbound; off is direct HTTPS. Repo zip " +
    "and asset downloads save to Downloads/Sitra; very large " +
    "downloads can hit relay envelope limits. Actions secrets are " +
    "encrypted in-app with a libsodium sealed box before sending."

private fun JSONArray.objects(): List<JSONObject> =
    (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.s(key: String): String =
    if (isNull(key)) "" else optString(key)

private fun fmtSize(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    bytes >= 1_000 -> "%.1f KB".format(bytes / 1e3)
    else -> "$bytes B"
}

@Composable
fun GitHubScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var accounts by remember {
        mutableStateOf(UtilityAccounts.load(context))
    }
    var stack by remember { mutableStateOf(listOf<GhPage>(GhPage.Home)) }
    val page = stack.last()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var homeTab by remember { mutableStateOf("Repos") }
    var lastFetch by remember { mutableLongStateOf(0L) }
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Payloads
    var repos by remember { mutableStateOf(JSONArray()) }
    var explore by remember { mutableStateOf(JSONArray()) }
    var repoObj by remember { mutableStateOf<JSONObject?>(null) }
    var readme by remember { mutableStateOf("") }
    var contents by remember { mutableStateOf(JSONArray()) }
    var fileObj by remember { mutableStateOf<JSONObject?>(null) }
    var issues by remember { mutableStateOf(JSONArray()) }
    var issueObj by remember { mutableStateOf<JSONObject?>(null) }
    var comments by remember { mutableStateOf(JSONArray()) }
    var workflows by remember { mutableStateOf(JSONArray()) }
    var runs by remember { mutableStateOf(JSONArray()) }
    var runObj by remember { mutableStateOf<JSONObject?>(null) }
    var jobs by remember { mutableStateOf(JSONArray()) }
    var logText by remember { mutableStateOf("") }
    var variables by remember { mutableStateOf(JSONArray()) }
    var secrets by remember { mutableStateOf(JSONArray()) }
    var releases by remember { mutableStateOf(JSONArray()) }
    var branches by remember { mutableStateOf(JSONArray()) }
    var commits by remember { mutableStateOf(JSONArray()) }
    var gists by remember { mutableStateOf(JSONArray()) }
    var notifications by remember { mutableStateOf(JSONArray()) }
    var userObj by remember { mutableStateOf<JSONObject?>(null) }
    var userRepos by remember { mutableStateOf(JSONArray()) }
    var starred by remember { mutableStateOf(false) }

    val account = accounts.activeGh
    val api = remember(account?.id, account?.token, settings) {
        account?.takeIf { it.token.isNotBlank() }?.let {
            GitHubApi(settings, it.token,
                useGnet = settings.useGnetFor("github"))
        }
    }

    fun push(p: GhPage) { stack = stack + p }
    fun pop() { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1) { pop() }

    fun run(label: String, block: suspend (GitHubApi) -> String?) {
        val a = api ?: run { error = "Add a GitHub account first."; return }
        if (busy) return
        busy = true; error = null
        scope.launch {
            runCatching { block(a) }
                .onSuccess { notice = it }
                .onFailure {
                    error = it.message ?: "GitHub request failed"
                    LogStore.log("github", "$label failed: ${it.message}")
                }
            busy = false
        }
    }

    fun saveAccounts(next: UtilityAccounts.State) {
        accounts = next
        UtilityAccounts.save(context, next)
    }

    suspend fun loadRepos(a: GitHubApi) {
        val arr = a.get("/user/repos?per_page=100&sort=updated").arr()
        repos = arr
        account?.let {
            GitHubStore.saveRepos(context, it.id, arr.toString())
            lastFetch = GitHubStore.lastFetch(context, it.id)
        }
    }

    suspend fun loadExplore(a: GitHubApi, query: String) {
        val q = GitHubApi.enc(query)
        val obj = a.get(
            "/search/repositories?q=$q&sort=stars&order=desc&per_page=50",
        ).obj()
        explore = obj.optJSONArray("items") ?: JSONArray()
        GitHubStore.saveExplore(context, explore.toString())
    }

    suspend fun openRepo(a: GitHubApi, full: String) {
        repoObj = a.get("/repos/$full").obj()
        readme = ""
        starred = a.get("/user/starred/$full").status == 204
        runCatching {
            val r = a.get("/repos/$full/readme").obj()
            readme = decodeB64(r.s("content"))
        }
    }

    LaunchedEffect(account?.id) {
        account?.let {
            lastFetch = GitHubStore.lastFetch(context, it.id)
            val cached = GitHubStore.loadRepos(context, it.id)
            if (cached.isNotBlank()) {
                repos = runCatching { JSONArray(cached) }
                    .getOrDefault(JSONArray())
            }
        }
        val cachedExplore = GitHubStore.loadExplore(context)
        if (cachedExplore.isNotBlank()) {
            explore = runCatching { JSONArray(cachedExplore) }
                .getOrDefault(JSONArray())
        }
        if (api != null && !GitHubControl.stopped.value) {
            run("load repos") { loadRepos(it); null }
        }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(25_000); nowTick = System.currentTimeMillis() }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (val p = page) {
                    GhPage.Home -> "GitHub"
                    is GhPage.Repo -> p.full
                    is GhPage.Files -> p.path.ifBlank { p.full }
                    is GhPage.FileView -> p.path.substringAfterLast('/')
                    is GhPage.Issues ->
                        if (p.pulls) "Pull requests" else "Issues"
                    is GhPage.Issue -> "#${p.number}"
                    is GhPage.Actions -> "Actions"
                    is GhPage.Run -> "Run ${p.id}"
                    is GhPage.Vars -> "Variables & secrets"
                    is GhPage.Releases -> "Releases"
                    is GhPage.Branches -> "Branches"
                    is GhPage.Commits -> "Commits"
                    is GhPage.User -> p.login
                },
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (busy) CircularProgressIndicator(
                Modifier.size(18.dp), strokeWidth = 2.dp)
            if (page is GhPage.Home) {
                FetchTag(lastFetch, nowTick)
                IconButton(onClick = {
                    GitHubControl.resume()
                    run("refresh") { loadRepos(it); "Refreshed." }
                }) {
                    Icon(Icons.Outlined.Refresh, "Refresh",
                        Modifier.size(20.dp))
                }
            }
            InfoButton("GitHub", GH_INFO)
        }
        error?.let { InfoBanner(it) }
        notice?.let { n ->
            RelayCard {
                Text(n, Modifier.padding(horizontal = 18.dp,
                    vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (account == null || api == null) {
            AccountSection(
                accounts = accounts, busy = busy,
                onSave = { saveAccounts(it) },
                verify = { token, done ->
                    scope.launch {
                        busy = true
                        runCatching {
                            GitHubApi(settings, token,
                                settings.useGnetFor("github"))
                                .get("/user").obj()
                        }.onSuccess { done(it, null) }
                            .onFailure { done(null, it.message) }
                        busy = false
                    }
                },
            )
            Spacer(Modifier.height(16.dp))
            return@Column
        }

        when (val p = page) {
            GhPage.Home -> HomeSection(
                tab = homeTab, onTab = { homeTab = it },
                account = account, accounts = accounts,
                repos = repos, explore = explore,
                gists = gists, notifications = notifications,
                busy = busy,
                onSaveAccounts = { saveAccounts(it) },
                verify = { token, done ->
                    scope.launch {
                        busy = true
                        runCatching {
                            GitHubApi(settings, token,
                                settings.useGnetFor("github"))
                                .get("/user").obj()
                        }.onSuccess { done(it, null) }
                            .onFailure { done(null, it.message) }
                        busy = false
                    }
                },
                run = { label, block -> run(label, block) },
                loadRepos = { loadRepos(it) },
                loadExplore = { a, q -> loadExplore(a, q) },
                setGists = { gists = it },
                setNotifications = { notifications = it },
                openRepo = { full ->
                    push(GhPage.Repo(full))
                    run("repo") { openRepo(it, full); null }
                },
                openUser = { login ->
                    push(GhPage.User(login))
                    run("user") { a ->
                        userObj = a.get("/users/$login").obj()
                        userRepos = a.get(
                            "/users/$login/repos?per_page=50&sort=updated",
                        ).arr()
                        null
                    }
                },
                saveDownload = { name, bytes, mime ->
                    AiStore.saveToDownloads(context, name, bytes, mime)
                },
            )
            is GhPage.Repo -> RepoSection(
                full = p.full, repo = repoObj, readme = readme,
                starred = starred, busy = busy,
                run = { l, b -> run(l, b) },
                refresh = { run("repo") { openRepo(it, p.full); null } },
                setStarred = { starred = it },
                saveDownload = { name, bytes, mime ->
                    AiStore.saveToDownloads(context, name, bytes, mime)
                },
                go = { dest ->
                    push(dest)
                    run("load") { a ->
                        when (dest) {
                            is GhPage.Files -> contents = a.get(
                                "/repos/${p.full}/contents" +
                                    if (dest.path.isBlank()) ""
                                    else "/" + GitHubApi.encPath(dest.path) +
                                        "?ref=" + GitHubApi.enc(dest.ref)
                            ).arr()
                            is GhPage.Issues -> issues = loadIssues(
                                a, p.full, dest.pulls, "open")
                            is GhPage.Actions -> {
                                workflows = a.get(
                                    "/repos/${p.full}/actions/workflows" +
                                        "?per_page=50",
                                ).obj().optJSONArray("workflows")
                                    ?: JSONArray()
                                runs = a.get(
                                    "/repos/${p.full}/actions/runs" +
                                        "?per_page=30",
                                ).obj().optJSONArray("workflow_runs")
                                    ?: JSONArray()
                            }
                            is GhPage.Vars -> {
                                variables = a.get(
                                    "/repos/${p.full}/actions/variables" +
                                        "?per_page=100",
                                ).obj().optJSONArray("variables")
                                    ?: JSONArray()
                                secrets = a.get(
                                    "/repos/${p.full}/actions/secrets" +
                                        "?per_page=100",
                                ).obj().optJSONArray("secrets")
                                    ?: JSONArray()
                            }
                            is GhPage.Releases -> releases = a.get(
                                "/repos/${p.full}/releases?per_page=30",
                            ).arr()
                            is GhPage.Branches -> branches = a.get(
                                "/repos/${p.full}/branches?per_page=100",
                            ).arr()
                            is GhPage.Commits -> commits = a.get(
                                "/repos/${p.full}/commits?per_page=30",
                            ).arr()
                            else -> {}
                        }
                        null
                    }
                },
                openUser = { login ->
                    push(GhPage.User(login))
                    run("user") { a ->
                        userObj = a.get("/users/$login").obj()
                        userRepos = a.get(
                            "/users/$login/repos?per_page=50&sort=updated",
                        ).arr()
                        null
                    }
                },
                afterDelete = { pop(); run("repos") { loadRepos(it); null } },
            )
            is GhPage.Files -> FilesSection(
                full = p.full, path = p.path, ref = p.ref,
                contents = contents, busy = busy,
                run = { l, b -> run(l, b) },
                reload = {
                    run("files") { a ->
                        contents = a.get(
                            "/repos/${p.full}/contents" +
                                if (p.path.isBlank()) ""
                                else "/" + GitHubApi.encPath(p.path) +
                                    "?ref=" + GitHubApi.enc(p.ref),
                        ).arr()
                        null
                    }
                },
                openDir = { path ->
                    push(GhPage.Files(p.full, path, p.ref))
                    run("files") { a ->
                        contents = a.get(
                            "/repos/${p.full}/contents/" +
                                GitHubApi.encPath(path) +
                                "?ref=" + GitHubApi.enc(p.ref),
                        ).arr()
                        null
                    }
                },
                openFile = { path ->
                    push(GhPage.FileView(p.full, path, p.ref))
                    run("file") { a ->
                        fileObj = a.get(
                            "/repos/${p.full}/contents/" +
                                GitHubApi.encPath(path) +
                                "?ref=" + GitHubApi.enc(p.ref),
                        ).obj()
                        null
                    }
                },
            )
            is GhPage.FileView -> FileSection(
                full = p.full, path = p.path, ref = p.ref,
                file = fileObj, busy = busy,
                run = { l, b -> run(l, b) },
                setFile = { fileObj = it },
                afterDelete = { pop() },
                saveDownload = { name, bytes, mime ->
                    AiStore.saveToDownloads(context, name, bytes, mime)
                },
                copy = { clipboard.setText(AnnotatedString(it)) },
            )
            is GhPage.Issues -> IssuesSection(
                full = p.full, pulls = p.pulls, issues = issues,
                busy = busy, run = { l, b -> run(l, b) },
                setIssues = { issues = it },
                open = { number ->
                    push(GhPage.Issue(p.full, number, p.pulls))
                    run("issue") { a ->
                        issueObj = if (p.pulls) {
                            a.get("/repos/${p.full}/pulls/$number").obj()
                        } else {
                            a.get("/repos/${p.full}/issues/$number").obj()
                        }
                        comments = a.get(
                            "/repos/${p.full}/issues/$number/comments" +
                                "?per_page=100",
                        ).arr()
                        null
                    }
                },
            )
            is GhPage.Issue -> IssueSection(
                full = p.full, number = p.number, pull = p.pull,
                issue = issueObj, comments = comments, busy = busy,
                run = { l, b -> run(l, b) },
                setIssue = { issueObj = it },
                setComments = { comments = it },
            )
            is GhPage.Actions -> ActionsSection(
                full = p.full, workflows = workflows, runs = runs,
                busy = busy, run = { l, b -> run(l, b) },
                setRuns = { runs = it },
                openRun = { id ->
                    push(GhPage.Run(p.full, id))
                    run("run") { a ->
                        runObj = a.get(
                            "/repos/${p.full}/actions/runs/$id").obj()
                        jobs = a.get(
                            "/repos/${p.full}/actions/runs/$id/jobs" +
                                "?per_page=50",
                        ).obj().optJSONArray("jobs") ?: JSONArray()
                        logText = ""
                        null
                    }
                },
            )
            is GhPage.Run -> RunSection(
                full = p.full, id = p.id, runObj = runObj,
                jobs = jobs, logText = logText, busy = busy,
                run = { l, b -> run(l, b) },
                setLog = { logText = it },
                setRun = { runObj = it },
                saveDownload = { name, bytes, mime ->
                    AiStore.saveToDownloads(context, name, bytes, mime)
                },
            )
            is GhPage.Vars -> VarsSection(
                full = p.full, variables = variables,
                secrets = secrets, busy = busy,
                run = { l, b -> run(l, b) },
                setVariables = { variables = it },
                setSecrets = { secrets = it },
            )
            is GhPage.Releases -> ReleasesSection(
                full = p.full, releases = releases, busy = busy,
                run = { l, b -> run(l, b) },
                setReleases = { releases = it },
                saveDownload = { name, bytes, mime ->
                    AiStore.saveToDownloads(context, name, bytes, mime)
                },
            )
            is GhPage.Branches -> BranchesSection(
                full = p.full, branches = branches, busy = busy,
                run = { l, b -> run(l, b) },
                setBranches = { branches = it },
                openFiles = { ref ->
                    push(GhPage.Files(p.full, "", ref))
                    run("files") { a ->
                        contents = a.get(
                            "/repos/${p.full}/contents?ref=" +
                                GitHubApi.enc(ref),
                        ).arr()
                        null
                    }
                },
            )
            is GhPage.Commits -> CommitsSection(commits)
            is GhPage.User -> UserSection(
                login = p.login, user = userObj, repos = userRepos,
                busy = busy, run = { l, b -> run(l, b) },
                openRepo = { full ->
                    push(GhPage.Repo(full))
                    run("repo") { openRepo(it, full); null }
                },
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

private fun decodeB64(content: String): String = runCatching {
    String(Base64.decode(content.replace("\n", ""), Base64.DEFAULT),
        Charsets.UTF_8)
}.getOrDefault("")

private suspend fun loadIssues(
    a: GitHubApi, full: String, pulls: Boolean, state: String,
): JSONArray = if (pulls) {
    a.get("/repos/$full/pulls?state=$state&per_page=50").arr()
} else {
    val arr = a.get(
        "/repos/$full/issues?state=$state&per_page=50").arr()
    JSONArray(arr.objects().filter { !it.has("pull_request") })
}

@Composable
private fun FetchTag(lastFetch: Long, now: Long) {
    val ageMin = if (lastFetch == 0L) -1
        else (now - lastFetch) / 60_000
    val label = when {
        ageMin < 0 -> "never"
        ageMin < 1 -> "now"
        ageMin < 60 -> "${ageMin}m"
        else -> "${ageMin / 60}h"
    }
    val color = when {
        ageMin in 0..4 -> Color(0xFF22C55E)
        ageMin in 5..60 -> Color(0xFFF59E0B)
        else -> Color(0xFFEF4444)
    }
    SmallChip("fetch $label")
    Box(Modifier.size(8.dp)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawCircle(color)
        }
    }
}

@Composable
private fun ChipRow(
    options: List<String>, selected: String, onSelect: (String) -> Unit,
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { opt ->
            if (opt == selected) {
                Button(onClick = { onSelect(opt) }) { Text(opt) }
            } else {
                OutlinedButton(onClick = { onSelect(opt) }) { Text(opt) }
            }
        }
    }
}

@Composable
private fun RepoRow(repo: JSONObject, onClick: () -> Unit) {
    RelayCard {
        Column(
            Modifier.fillMaxWidth().clickable { onClick() }
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(repo.s("full_name").ifBlank { repo.s("name") },
                    fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (repo.optBoolean("private")) SmallChip("private")
                if (repo.optBoolean("fork")) SmallChip("fork")
            }
            if (repo.s("description").isNotBlank()) {
                Text(repo.s("description"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (repo.s("language").isNotBlank()) {
                    SmallChip(repo.s("language"))
                }
                SmallChip("stars ${repo.optInt("stargazers_count")}")
                SmallChip("forks ${repo.optInt("forks_count")}")
                if (repo.optInt("open_issues_count") > 0) {
                    SmallChip("issues ${repo.optInt("open_issues_count")}")
                }
            }
        }
    }
}

@Composable
private fun AccountSection(
    accounts: UtilityAccounts.State,
    busy: Boolean,
    onSave: (UtilityAccounts.State) -> Unit,
    verify: (String, (JSONObject?, String?) -> Unit) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<GhAccount?>(null) }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionLabel("GitHub accounts")
            accounts.ghAccounts.forEach { acc ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(acc.name.ifBlank { acc.username },
                            fontWeight = FontWeight.Medium)
                        Text(
                            "@" + acc.username + "  token …" +
                                acc.token.takeLast(4),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    if (accounts.activeGh?.id == acc.id) {
                        SmallChip("active")
                    }
                    TextButton(onClick = {
                        onSave(accounts.copy(activeGhId = acc.id))
                    }) { Text("Use") }
                    IconButton(onClick = {
                        editing = acc; name = acc.name; token = ""
                    }) {
                        Icon(Icons.Outlined.Edit, "Rename",
                            Modifier.size(18.dp))
                    }
                    IconButton(onClick = {
                        onSave(accounts.copy(
                            ghAccounts = accounts.ghAccounts
                                .filter { it.id != acc.id },
                        ))
                    }) {
                        Icon(Icons.Outlined.Delete, "Remove",
                            Modifier.size(18.dp))
                    }
                }
            }
            OutlinedTextField(
                name, { name = it }, label = { Text("Name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
            )
            OutlinedTextField(
                token, { token = it },
                label = {
                    Text(if (editing == null) "Personal access token"
                        else "New token (blank keeps current)")
                },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            msg?.let { Text(it,
                style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && (token.isNotBlank() ||
                        editing != null),
                    onClick = {
                        val edit = editing
                        if (edit != null && token.isBlank()) {
                            onSave(accounts.copy(
                                ghAccounts = accounts.ghAccounts.map {
                                    if (it.id == edit.id) {
                                        it.copy(name = name)
                                    } else it
                                },
                            ))
                            editing = null; name = ""
                            msg = "Renamed."
                        } else {
                            verify(token.trim()) { user, err ->
                                if (user == null) {
                                    msg = err ?: "Verify failed"
                                } else {
                                    val acc = GhAccount(
                                        id = edit?.id
                                            ?: java.util.UUID
                                                .randomUUID().toString(),
                                        name = name.ifBlank {
                                            user.s("login")
                                        },
                                        token = token.trim(),
                                        username = user.s("login"),
                                        avatarUrl = user.s("avatar_url"),
                                    )
                                    onSave(accounts.copy(
                                        ghAccounts = if (edit == null) {
                                            accounts.ghAccounts + acc
                                        } else accounts.ghAccounts.map {
                                            if (it.id == edit.id) acc
                                            else it
                                        },
                                        activeGhId = acc.id,
                                    ))
                                    editing = null; name = ""; token = ""
                                    msg = "Verified as @" +
                                        user.s("login")
                                }
                            }
                        }
                    },
                ) { Text(if (editing == null) "Verify & add" else "Save") }
                if (editing != null) {
                    OutlinedButton(onClick = {
                        editing = null; name = ""; token = ""
                    }) { Text("Cancel") }
                }
            }
            Text(
                "Token: github.com Settings, Developer settings, " +
                    "Personal access tokens. Fine-grained with " +
                    "Contents/Issues/Pull requests/Actions/" +
                    "Variables/Secrets read-write, or classic " +
                    "repo + workflow scopes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HomeSection(
    tab: String, onTab: (String) -> Unit,
    account: GhAccount, accounts: UtilityAccounts.State,
    repos: JSONArray, explore: JSONArray,
    gists: JSONArray, notifications: JSONArray,
    busy: Boolean,
    onSaveAccounts: (UtilityAccounts.State) -> Unit,
    verify: (String, (JSONObject?, String?) -> Unit) -> Unit,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    loadRepos: suspend (GitHubApi) -> Unit,
    loadExplore: suspend (GitHubApi, String) -> Unit,
    setGists: (JSONArray) -> Unit,
    setNotifications: (JSONArray) -> Unit,
    openRepo: (String) -> Unit,
    openUser: (String) -> Unit,
    saveDownload: (String, ByteArray, String) -> String,
) {
    var showAccounts by remember { mutableStateOf(false) }
    RelayCard {
        Row(
            Modifier.fillMaxWidth().clickable {
                showAccounts = !showAccounts
            }.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(account.name.ifBlank { account.username },
                    fontWeight = FontWeight.Medium)
                Text("@" + account.username,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SmallChip(if (showAccounts) "hide" else "accounts")
        }
    }
    if (showAccounts) {
        AccountSection(accounts, busy, onSaveAccounts, verify)
    }
    ChipRow(listOf("Repos", "Explore", "Gists", "Alerts"), tab) {
        onTab(it)
        when (it) {
            "Gists" -> run("gists") { a ->
                setGists(a.get("/gists?per_page=50").arr()); null
            }
            "Alerts" -> run("notifications") { a ->
                setNotifications(
                    a.get("/notifications?per_page=50").arr()); null
            }
            "Explore" -> if (explore.length() == 0) {
                run("explore") { a ->
                    loadExplore(a, "stars:>5000"); null
                }
            }
        }
    }
    when (tab) {
        "Repos" -> ReposTab(repos, busy, run, loadRepos, openRepo)
        "Explore" -> ExploreTab(
            explore, busy, run, loadExplore, openRepo, openUser)
        "Gists" -> GistsTab(gists, busy, run, setGists)
        "Alerts" -> AlertsTab(
            notifications, busy, run, setNotifications, openRepo)
    }
}

@Composable
private fun ReposTab(
    repos: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    loadRepos: suspend (GitHubApi) -> Unit,
    openRepo: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDesc by remember { mutableStateOf("") }
    var newPrivate by remember { mutableStateOf(true) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            query, { query = it },
            label = { Text("Filter my repos") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            modifier = Modifier.weight(1f), singleLine = true,
        )
        IconButton(onClick = { showCreate = !showCreate }) {
            Icon(Icons.Outlined.Add, "Create repo")
        }
    }
    if (showCreate) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionLabel("Create repository")
                OutlinedTextField(newName, { newName = it },
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(newDesc, { newDesc = it },
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Private", Modifier.weight(1f))
                    Switch(newPrivate, { newPrivate = it })
                }
                Button(
                    enabled = !busy && newName.isNotBlank(),
                    onClick = {
                        run("create repo") { a ->
                            val r = a.post("/user/repos", JSONObject()
                                .put("name", newName.trim())
                                .put("description", newDesc)
                                .put("private", newPrivate)
                                .put("auto_init", true)).obj()
                            loadRepos(a)
                            showCreate = false; newName = ""
                            "Created " + r.s("full_name")
                        }
                    },
                ) { Text("Create") }
            }
        }
    }
    val filtered = repos.objects().filter {
        query.isBlank() || it.s("full_name")
            .contains(query, ignoreCase = true) ||
            it.s("description").contains(query, ignoreCase = true)
    }
    if (filtered.isEmpty()) {
        Text("No repositories. Tap refresh or create one.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    filtered.forEach { repo ->
        RepoRow(repo) { openRepo(repo.s("full_name")) }
    }
}

@Composable
private fun ExploreTab(
    explore: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    loadExplore: suspend (GitHubApi, String) -> Unit,
    openRepo: (String) -> Unit,
    openUser: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("Repos") }
    var results by remember { mutableStateOf(JSONArray()) }
    var searched by remember { mutableStateOf(false) }
    ChipRow(listOf("Repos", "Users", "Code"), kind) { kind = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            query, { query = it },
            label = { Text("Search GitHub") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            modifier = Modifier.weight(1f), singleLine = true,
        )
        Button(
            enabled = !busy && query.isNotBlank(),
            onClick = {
                run("search") { a ->
                    val q = GitHubApi.enc(query.trim())
                    val path = when (kind) {
                        "Users" -> "/search/users?q=$q&per_page=50"
                        "Code" -> "/search/code?q=$q&per_page=50"
                        else -> "/search/repositories?q=$q" +
                            "&sort=stars&order=desc&per_page=50"
                    }
                    results = a.get(path).obj()
                        .optJSONArray("items") ?: JSONArray()
                    searched = true
                    null
                }
            },
        ) { Text("Search") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            run("trending") { a ->
                val since = java.text.SimpleDateFormat(
                    "yyyy-MM-dd", java.util.Locale.US,
                ).format(java.util.Date(
                    System.currentTimeMillis() - 30L * 86400_000))
                loadExplore(a, "created:>$since stars:>100")
                searched = false
                null
            }
        }) { Text("Trending 30d") }
        OutlinedButton(onClick = {
            run("popular") { a ->
                loadExplore(a, "stars:>5000"); searched = false; null
            }
        }) { Text("Most starred") }
    }
    val list = if (searched) results else explore
    if (list.length() == 0) {
        Text("Nothing here yet. Search or tap Trending.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    list.objects().forEach { item ->
        when {
            item.has("full_name") ->
                RepoRow(item) { openRepo(item.s("full_name")) }
            item.has("login") -> RelayCard {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        openUser(item.s("login"))
                    }.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("@" + item.s("login"),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f))
                    SmallChip(item.s("type"))
                }
            }
            else -> RelayCard {
                Column(
                    Modifier.fillMaxWidth().clickable {
                        val full = item.optJSONObject("repository")
                            ?.s("full_name").orEmpty()
                        if (full.isNotBlank()) openRepo(full)
                    }.padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    Text(item.s("path"),
                        fontWeight = FontWeight.Medium)
                    Text(
                        item.optJSONObject("repository")
                            ?.s("full_name").orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun GistsTab(
    gists: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setGists: (JSONArray) -> Unit,
) {
    var showCreate by remember { mutableStateOf(false) }
    var desc by remember { mutableStateOf("") }
    var filename by remember { mutableStateOf("note.txt") }
    var content by remember { mutableStateOf("") }
    var public by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { showCreate = !showCreate }) {
        Text("New gist")
    }
    if (showCreate) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(desc, { desc = it },
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(filename, { filename = it },
                    label = { Text("Filename") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(content, { content = it },
                    label = { Text("Content") },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 120.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Public", Modifier.weight(1f))
                    Switch(public, { public = it })
                }
                Button(
                    enabled = !busy && content.isNotBlank(),
                    onClick = {
                        run("create gist") { a ->
                            a.post("/gists", JSONObject()
                                .put("description", desc)
                                .put("public", public)
                                .put("files", JSONObject().put(
                                    filename.trim().ifBlank { "note.txt" },
                                    JSONObject().put("content", content),
                                ))).obj()
                            setGists(a.get("/gists?per_page=50").arr())
                            showCreate = false; content = ""
                            "Gist created."
                        }
                    },
                ) { Text("Create gist") }
            }
        }
    }
    if (gists.length() == 0) {
        Text("No gists loaded.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    gists.objects().forEach { gist ->
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(gist.s("description")
                        .ifBlank { "Gist " + gist.s("id").take(8) },
                        fontWeight = FontWeight.Medium)
                    val files = gist.optJSONObject("files")
                    Text(
                        files?.keys()?.asSequence()
                            ?.joinToString(", ").orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                if (gist.optBoolean("public")) SmallChip("public")
                IconButton(onClick = {
                    run("delete gist") { a ->
                        a.delete("/gists/" + gist.s("id")).ok()
                        setGists(a.get("/gists?per_page=50").arr())
                        "Gist deleted."
                    }
                }) {
                    Icon(Icons.Outlined.Delete, "Delete gist",
                        Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun AlertsTab(
    notifications: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setNotifications: (JSONArray) -> Unit,
    openRepo: (String) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            run("notifications") { a ->
                setNotifications(
                    a.get("/notifications?per_page=50").arr()); null
            }
        }) { Text("Refresh") }
        OutlinedButton(onClick = {
            run("mark all") { a ->
                a.put("/notifications").ok()
                setNotifications(JSONArray())
                "All marked read."
            }
        }) { Text("Mark all read") }
    }
    if (notifications.length() == 0) {
        Text("No unread notifications.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    notifications.objects().forEach { n ->
        val subject = n.optJSONObject("subject")
        val repoFull = n.optJSONObject("repository")
            ?.s("full_name").orEmpty()
        RelayCard {
            Row(
                Modifier.fillMaxWidth().clickable {
                    if (repoFull.isNotBlank()) openRepo(repoFull)
                }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(subject?.s("title").orEmpty(),
                        fontWeight = FontWeight.Medium)
                    Text(repoFull + "  " + subject?.s("type").orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                }
                TextButton(onClick = {
                    run("mark read") { a ->
                        a.patch("/notifications/threads/" + n.s("id"),
                            JSONObject()).ok()
                        setNotifications(JSONArray(
                            notifications.objects()
                                .filter { it.s("id") != n.s("id") }))
                        null
                    }
                }) { Text("Read") }
            }
        }
    }
}

@Composable
private fun RepoSection(
    full: String, repo: JSONObject?, readme: String,
    starred: Boolean, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    refresh: () -> Unit,
    setStarred: (Boolean) -> Unit,
    saveDownload: (String, ByteArray, String) -> String,
    go: (GhPage) -> Unit,
    openUser: (String) -> Unit,
    afterDelete: () -> Unit,
) {
    var rename by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (repo == null) {
        Text("Loading repository…",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = refresh) { Text("Retry") }
        return
    }
    val branch = repo.s("default_branch").ifBlank { "main" }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(full, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                if (repo.optBoolean("private")) SmallChip("private")
                IconButton(onClick = {
                    run("star") { a ->
                        if (starred) {
                            a.delete("/user/starred/$full").ok()
                            setStarred(false); "Unstarred."
                        } else {
                            a.put("/user/starred/$full").ok()
                            setStarred(true); "Starred."
                        }
                    }
                }) {
                    Icon(
                        if (starred) Icons.Outlined.Star
                        else Icons.Outlined.StarBorder,
                        "Star", Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = refresh) {
                    Icon(Icons.Outlined.Refresh, "Refresh",
                        Modifier.size(20.dp))
                }
            }
            if (repo.s("description").isNotBlank()) {
                Text(repo.s("description"))
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmallChip("branch $branch")
                if (repo.s("language").isNotBlank()) {
                    SmallChip(repo.s("language"))
                }
                SmallChip("stars ${repo.optInt("stargazers_count")}")
                SmallChip("forks ${repo.optInt("forks_count")}")
                SmallChip("watch ${repo.optInt("watchers_count")}")
                SmallChip(fmtSize(repo.optLong("size") * 1024))
            }
            Text(
                "Owner @" + repo.optJSONObject("owner")
                    ?.s("login").orEmpty() + "  updated " +
                    repo.s("updated_at").take(10),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable {
                    val login = repo.optJSONObject("owner")
                        ?.s("login").orEmpty()
                    if (login.isNotBlank()) openUser(login)
                },
            )
        }
    }
    val sections = listOf(
        "Files" to GhPage.Files(full, "", branch),
        "Issues" to GhPage.Issues(full, false),
        "Pulls" to GhPage.Issues(full, true),
        "Actions" to GhPage.Actions(full),
        "Releases" to GhPage.Releases(full),
        "Branches" to GhPage.Branches(full),
        "Commits" to GhPage.Commits(full),
        "Vars" to GhPage.Vars(full),
    )
    sections.chunked(4).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { (label, dest) ->
                OutlinedButton(
                    onClick = { go(dest) },
                    modifier = Modifier.weight(1f),
                ) { Text(label, maxLines = 1) }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = !busy,
            onClick = {
                run("download zip") { a ->
                    val r = a.request("GET",
                        "/repos/$full/zipball/$branch").ok()
                    val name = full.replace('/', '-') +
                        "-$branch.zip"
                    "Saved " + saveDownload(name, r.body,
                        "application/zip") +
                        " (${fmtSize(r.body.size.toLong())})"
                }
            },
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Outlined.Download, null,
                Modifier.size(18.dp))
            Text(" Zip")
        }
        OutlinedButton(
            enabled = !busy,
            onClick = {
                run("fork") { a ->
                    val r = a.post("/repos/$full/forks").obj()
                    "Forked to " + r.s("full_name")
                }
            },
            modifier = Modifier.weight(1f),
        ) { Text("Fork") }
        OutlinedButton(
            onClick = { showRename = !showRename },
            modifier = Modifier.weight(1f),
        ) { Text("Manage") }
    }
    if (showRename) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionLabel("Manage repository")
                OutlinedTextField(rename, { rename = it },
                    label = { Text("New name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && rename.isNotBlank(),
                        onClick = {
                            run("rename") { a ->
                                a.patch("/repos/$full", JSONObject()
                                    .put("name", rename.trim())).obj()
                                "Renamed. Reopen the repo from the list."
                            }
                        },
                    ) { Text("Rename") }
                    OutlinedButton(onClick = {
                        run("visibility") { a ->
                            val priv = repo.optBoolean("private")
                            a.patch("/repos/$full", JSONObject()
                                .put("private", !priv)).obj()
                            refresh()
                            if (priv) "Now public." else "Now private."
                        }
                    }) {
                        Text(if (repo.optBoolean("private")) {
                            "Make public"
                        } else "Make private")
                    }
                }
                OutlinedButton(onClick = { confirmDelete = true }) {
                    Text("Delete repository",
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $full?") },
            text = { Text("This cannot be undone. The token needs " +
                "admin/delete permission.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    run("delete repo") { a ->
                        a.delete("/repos/$full").ok()
                        afterDelete()
                        "Repository deleted."
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (readme.isNotBlank()) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionLabel("README")
                AiMarkdown(readme,
                    MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun FilesSection(
    full: String, path: String, ref: String,
    contents: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    reload: () -> Unit,
    openDir: (String) -> Unit,
    openFile: (String) -> Unit,
) {
    var showNew by remember { mutableStateOf(false) }
    var newPath by remember { mutableStateOf("") }
    var newContent by remember { mutableStateOf("") }
    var commitMsg by remember { mutableStateOf("Create file via Sitra") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            full + if (path.isBlank()) "" else "/$path",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        SmallChip(ref)
        IconButton(onClick = { showNew = !showNew }) {
            Icon(Icons.Outlined.Add, "New file")
        }
        IconButton(onClick = reload) {
            Icon(Icons.Outlined.Refresh, "Refresh",
                Modifier.size(20.dp))
        }
    }
    if (showNew) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionLabel("New file")
                OutlinedTextField(newPath, { newPath = it },
                    label = { Text("Path (e.g. docs/note.md)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(newContent, { newContent = it },
                    label = { Text("Content") },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 120.dp))
                OutlinedTextField(commitMsg, { commitMsg = it },
                    label = { Text("Commit message") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                Button(
                    enabled = !busy && newPath.isNotBlank(),
                    onClick = {
                        run("create file") { a ->
                            val target = if (path.isBlank()) {
                                newPath.trim()
                            } else path + "/" + newPath.trim()
                            a.put(
                                "/repos/$full/contents/" +
                                    GitHubApi.encPath(target),
                                JSONObject()
                                    .put("message", commitMsg)
                                    .put("branch", ref)
                                    .put("content", Base64
                                        .encodeToString(
                                            newContent.toByteArray(),
                                            Base64.NO_WRAP)),
                            ).obj()
                            showNew = false; newPath = ""
                            newContent = ""
                            reload()
                            "File created."
                        }
                    },
                ) { Text("Create file") }
            }
        }
    }
    if (contents.length() == 0) {
        Text("Empty or still loading.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    contents.objects()
        .sortedWith(compareBy(
            { it.s("type") != "dir" }, { it.s("name").lowercase() }))
        .forEach { item ->
            val isDir = item.s("type") == "dir"
            RelayCard {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (isDir) openDir(item.s("path"))
                        else openFile(item.s("path"))
                    }.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (isDir) "▸ " else "") + item.s("name"),
                        fontWeight = if (isDir) FontWeight.Medium
                            else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isDir) {
                        SmallChip(fmtSize(item.optLong("size")))
                    }
                }
            }
        }
}

@Composable
private fun FileSection(
    full: String, path: String, ref: String,
    file: JSONObject?, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setFile: (JSONObject?) -> Unit,
    afterDelete: () -> Unit,
    saveDownload: (String, ByteArray, String) -> String,
    copy: (String) -> Unit,
) {
    if (file == null) {
        Text("Loading file…",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val text = remember(file.s("sha")) { decodeB64(file.s("content")) }
    var editing by remember(file.s("sha")) { mutableStateOf(false) }
    var draft by remember(file.s("sha")) { mutableStateOf(text) }
    var commitMsg by remember { mutableStateOf("Update via Sitra") }
    var confirmDelete by remember { mutableStateOf(false) }
    val isMd = path.endsWith(".md", ignoreCase = true)
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(path, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                SmallChip(fmtSize(file.optLong("size")))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { copy(text) }) {
                    Text("Copy")
                }
                OutlinedButton(onClick = {
                    run("download file") { a ->
                        val r = a.request("GET",
                            file.s("download_url")).ok()
                        "Saved " + saveDownload(
                            path.substringAfterLast('/'), r.body,
                            "application/octet-stream")
                    }
                }) { Text("Download") }
                OutlinedButton(onClick = { editing = !editing }) {
                    Text(if (editing) "View" else "Edit")
                }
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Outlined.Delete, "Delete file",
                        Modifier.size(20.dp))
                }
            }
        }
    }
    if (editing) {
        OutlinedTextField(draft, { draft = it },
            label = { Text("Content") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
            textStyle = MaterialTheme.typography.bodySmall
                .copy(fontFamily = FontFamily.Monospace),
        )
        OutlinedTextField(commitMsg, { commitMsg = it },
            label = { Text("Commit message") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(
            enabled = !busy,
            onClick = {
                run("save file") { a ->
                    val r = a.put(
                        "/repos/$full/contents/" +
                            GitHubApi.encPath(path),
                        JSONObject()
                            .put("message", commitMsg)
                            .put("branch", ref)
                            .put("sha", file.s("sha"))
                            .put("content", Base64.encodeToString(
                                draft.toByteArray(), Base64.NO_WRAP)),
                    ).obj()
                    setFile(r.optJSONObject("content")?.apply {
                        put("content", Base64.encodeToString(
                            draft.toByteArray(), Base64.NO_WRAP))
                        put("size", draft.toByteArray().size)
                        put("download_url", file.s("download_url"))
                    })
                    editing = false
                    "Committed."
                }
            },
        ) { Text("Commit changes") }
    } else if (text.isBlank()) {
        Text("Binary or empty file. Use Download.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (isMd) {
        RelayCard {
            Column(Modifier.padding(horizontal = 18.dp,
                vertical = 14.dp)) {
                AiMarkdown(text,
                    MaterialTheme.colorScheme.onSurface)
            }
        }
    } else {
        RelayCard {
            SelectionContainer {
                Text(
                    text.take(100_000),
                    style = MaterialTheme.typography.bodySmall
                        .copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.padding(
                        horizontal = 18.dp, vertical = 14.dp)
                        .horizontalScroll(rememberScrollState()),
                )
            }
        }
        if (text.length > 100_000) {
            Text("Preview truncated at 100k characters.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $path?") },
            text = { Text("Creates a delete commit on $ref.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    run("delete file") { a ->
                        a.delete(
                            "/repos/$full/contents/" +
                                GitHubApi.encPath(path),
                            JSONObject()
                                .put("message", "Delete via Sitra")
                                .put("branch", ref)
                                .put("sha", file.s("sha")),
                        ).ok()
                        afterDelete()
                        "File deleted."
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun IssuesSection(
    full: String, pulls: Boolean, issues: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setIssues: (JSONArray) -> Unit,
    open: (Int) -> Unit,
) {
    var state by remember { mutableStateOf("open") }
    var showCreate by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var labels by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            ChipRow(listOf("open", "closed", "all"), state) { s ->
                state = s
                run("issues") { a ->
                    setIssues(loadIssues(a, full, pulls, s)); null
                }
            }
        }
        if (!pulls) {
            IconButton(onClick = { showCreate = !showCreate }) {
                Icon(Icons.Outlined.Add, "New issue")
            }
        }
    }
    if (showCreate) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionLabel("New issue")
                OutlinedTextField(title, { title = it },
                    label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(body, { body = it },
                    label = { Text("Body (markdown)") },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 100.dp))
                OutlinedTextField(labels, { labels = it },
                    label = { Text("Labels, comma separated") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                Button(
                    enabled = !busy && title.isNotBlank(),
                    onClick = {
                        run("create issue") { a ->
                            val payload = JSONObject()
                                .put("title", title.trim())
                                .put("body", body)
                            val ls = labels.split(',')
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                            if (ls.isNotEmpty()) {
                                payload.put("labels", JSONArray(ls))
                            }
                            val r = a.post("/repos/$full/issues",
                                payload).obj()
                            setIssues(loadIssues(a, full, false, state))
                            showCreate = false; title = ""; body = ""
                            "Issue #" + r.optInt("number") + " created."
                        }
                    },
                ) { Text("Create issue") }
            }
        }
    }
    if (issues.length() == 0) {
        Text("No ${if (pulls) "pull requests" else "issues"} ($state).",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    issues.objects().forEach { issue ->
        RelayCard {
            Column(
                Modifier.fillMaxWidth().clickable {
                    open(issue.optInt("number"))
                }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "#${issue.optInt("number")} " + issue.s("title"),
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SmallChip(issue.s("state"))
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SmallChip("@" + issue.optJSONObject("user")
                        ?.s("login").orEmpty())
                    issue.optJSONArray("labels")?.objects()
                        ?.forEach { SmallChip(it.s("name")) }
                    if (issue.optInt("comments") > 0) {
                        SmallChip("comments " +
                            issue.optInt("comments"))
                    }
                }
            }
        }
    }
}

@Composable
private fun IssueSection(
    full: String, number: Int, pull: Boolean,
    issue: JSONObject?, comments: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setIssue: (JSONObject?) -> Unit,
    setComments: (JSONArray) -> Unit,
) {
    if (issue == null) {
        Text("Loading…",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var comment by remember { mutableStateOf("") }
    var labelText by remember { mutableStateOf("") }
    var mergeMethod by remember { mutableStateOf("merge") }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("#$number " + issue.s("title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmallChip(issue.s("state"))
                SmallChip("@" + issue.optJSONObject("user")
                    ?.s("login").orEmpty())
                issue.optJSONArray("labels")?.objects()
                    ?.forEach { SmallChip(it.s("name")) }
                if (pull) {
                    SmallChip(
                        issue.optJSONObject("head")?.s("ref")
                            .orEmpty() + " -> " +
                            issue.optJSONObject("base")?.s("ref")
                                .orEmpty())
                    if (issue.optBoolean("merged")) {
                        SmallChip("merged")
                    }
                }
            }
            if (issue.s("body").isNotBlank()) {
                AiMarkdown(issue.s("body"),
                    MaterialTheme.colorScheme.onSurface)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("state") { a ->
                            val next = if (issue.s("state") == "open") {
                                "closed"
                            } else "open"
                            val path = if (pull) {
                                "/repos/$full/pulls/$number"
                            } else "/repos/$full/issues/$number"
                            setIssue(a.patch(path, JSONObject()
                                .put("state", next)).obj())
                            "Now $next."
                        }
                    },
                ) {
                    Text(if (issue.s("state") == "open") "Close"
                        else "Reopen")
                }
                if (pull && issue.s("state") == "open") {
                    ChipRow(listOf("merge", "squash", "rebase"),
                        mergeMethod) { mergeMethod = it }
                }
            }
            if (pull && issue.s("state") == "open") {
                Button(
                    enabled = !busy,
                    onClick = {
                        run("merge") { a ->
                            val r = a.put(
                                "/repos/$full/pulls/$number/merge",
                                JSONObject()
                                    .put("merge_method", mergeMethod),
                            ).obj()
                            setIssue(a.get(
                                "/repos/$full/pulls/$number").obj())
                            r.s("message").ifBlank { "Merged." }
                        }
                    },
                ) { Text("Merge pull request") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(labelText, { labelText = it },
                    label = { Text("Add labels, comma separated") },
                    modifier = Modifier.weight(1f), singleLine = true)
                TextButton(
                    enabled = !busy && labelText.isNotBlank(),
                    onClick = {
                        run("labels") { a ->
                            val ls = labelText.split(',')
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                            a.post(
                                "/repos/$full/issues/$number/labels",
                                JSONObject().put("labels",
                                    JSONArray(ls)),
                            ).arr()
                            labelText = ""
                            setIssue(a.get(
                                "/repos/$full/issues/$number").obj())
                            "Labels added."
                        }
                    },
                ) { Text("Add") }
            }
        }
    }
    SectionLabel("Comments (${comments.length()})")
    comments.objects().forEach { c ->
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("@" + c.optJSONObject("user")
                        ?.s("login").orEmpty(),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f))
                    Text(c.s("created_at").take(10),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                    IconButton(onClick = {
                        run("delete comment") { a ->
                            a.delete("/repos/$full/issues/comments/" +
                                c.optLong("id")).ok()
                            setComments(a.get(
                                "/repos/$full/issues/$number" +
                                    "/comments?per_page=100").arr())
                            "Comment deleted."
                        }
                    }) {
                        Icon(Icons.Outlined.Delete, "Delete comment",
                            Modifier.size(18.dp))
                    }
                }
                AiMarkdown(c.s("body"),
                    MaterialTheme.colorScheme.onSurface)
            }
        }
    }
    OutlinedTextField(comment, { comment = it },
        label = { Text("Write a comment") },
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp))
    Button(
        enabled = !busy && comment.isNotBlank(),
        onClick = {
            run("comment") { a ->
                a.post("/repos/$full/issues/$number/comments",
                    JSONObject().put("body", comment)).obj()
                comment = ""
                setComments(a.get(
                    "/repos/$full/issues/$number/comments" +
                        "?per_page=100").arr())
                "Comment posted."
            }
        },
    ) { Text("Comment") }
}

@Composable
private fun ActionsSection(
    full: String, workflows: JSONArray, runs: JSONArray,
    busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setRuns: (JSONArray) -> Unit,
    openRun: (Long) -> Unit,
) {
    var dispatchRef by remember { mutableStateOf("main") }
    SectionLabel("Workflows")
    if (workflows.length() == 0) {
        Text("No workflows.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    OutlinedTextField(dispatchRef, { dispatchRef = it },
        label = { Text("Dispatch ref (branch/tag)") },
        modifier = Modifier.fillMaxWidth(), singleLine = true)
    workflows.objects().forEach { wf ->
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(wf.s("name"), fontWeight = FontWeight.Medium)
                    Text(wf.s("path"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                }
                SmallChip(wf.s("state"))
                TextButton(
                    enabled = !busy,
                    onClick = {
                        run("dispatch") { a ->
                            a.post(
                                "/repos/$full/actions/workflows/" +
                                    wf.optLong("id") + "/dispatches",
                                JSONObject().put("ref",
                                    dispatchRef.trim()
                                        .ifBlank { "main" }),
                            ).ok()
                            "Workflow dispatched on " +
                                dispatchRef.trim()
                        }
                    },
                ) { Text("Run") }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("Recent runs", Modifier.weight(1f))
        IconButton(onClick = {
            run("runs") { a ->
                setRuns(a.get("/repos/$full/actions/runs?per_page=30")
                    .obj().optJSONArray("workflow_runs")
                    ?: JSONArray())
                null
            }
        }) {
            Icon(Icons.Outlined.Refresh, "Refresh runs",
                Modifier.size(20.dp))
        }
    }
    runs.objects().forEach { r ->
        RelayCard {
            Column(
                Modifier.fillMaxWidth().clickable {
                    openRun(r.optLong("id"))
                }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "#" + r.optInt("run_number") + " " +
                            r.s("name"),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SmallChip(r.s("conclusion")
                        .ifBlank { r.s("status") })
                }
                Text(
                    r.s("head_branch") + "  " +
                        r.s("head_sha").take(7) + "  " +
                        r.s("created_at").take(16).replace('T', ' '),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RunSection(
    full: String, id: Long, runObj: JSONObject?,
    jobs: JSONArray, logText: String, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setLog: (String) -> Unit,
    setRun: (JSONObject?) -> Unit,
    saveDownload: (String, ByteArray, String) -> String,
) {
    if (runObj == null) {
        Text("Loading run…",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("#" + runObj.optInt("run_number") + " " +
                runObj.s("name"),
                fontWeight = FontWeight.SemiBold)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmallChip(runObj.s("status"))
                if (runObj.s("conclusion").isNotBlank()) {
                    SmallChip(runObj.s("conclusion"))
                }
                SmallChip(runObj.s("head_branch"))
                SmallChip(runObj.s("event"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("rerun") { a ->
                            a.post("/repos/$full/actions/runs/$id" +
                                "/rerun").ok()
                            "Re-run requested."
                        }
                    },
                ) { Text("Re-run") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("cancel") { a ->
                            a.post("/repos/$full/actions/runs/$id" +
                                "/cancel").ok()
                            setRun(a.get(
                                "/repos/$full/actions/runs/$id").obj())
                            "Cancel requested."
                        }
                    },
                ) { Text("Cancel") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("logs zip") { a ->
                            val r = a.request("GET",
                                "/repos/$full/actions/runs/$id/logs",
                            ).ok()
                            "Saved " + saveDownload(
                                "run-$id-logs.zip", r.body,
                                "application/zip")
                        }
                    },
                ) { Text("Logs zip") }
            }
        }
    }
    SectionLabel("Jobs")
    jobs.objects().forEach { job ->
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(job.s("name"), fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f))
                    SmallChip(job.s("conclusion")
                        .ifBlank { job.s("status") })
                }
                job.optJSONArray("steps")?.objects()?.forEach { step ->
                    Row {
                        Text(step.s("name"),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f))
                        Text(
                            step.s("conclusion")
                                .ifBlank { step.s("status") },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        run("job log") { a ->
                            val r = a.request("GET",
                                "/repos/$full/actions/jobs/" +
                                    job.optLong("id") + "/logs",
                                accept = "text/plain",
                            ).ok()
                            setLog(r.text.takeLast(60_000))
                            null
                        }
                    },
                ) { Text("View log") }
            }
        }
    }
    if (logText.isNotBlank()) {
        SectionLabel("Log")
        RelayCard {
            SelectionContainer {
                Text(
                    logText,
                    style = MaterialTheme.typography.bodySmall
                        .copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.padding(
                        horizontal = 18.dp, vertical = 14.dp)
                        .horizontalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Composable
private fun VarsSection(
    full: String, variables: JSONArray, secrets: JSONArray,
    busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setVariables: (JSONArray) -> Unit,
    setSecrets: (JSONArray) -> Unit,
) {
    var varName by remember { mutableStateOf("") }
    var varValue by remember { mutableStateOf("") }
    var secretName by remember { mutableStateOf("") }
    var secretValue by remember { mutableStateOf("") }

    suspend fun reloadVars(a: GitHubApi) {
        setVariables(a.get(
            "/repos/$full/actions/variables?per_page=100")
            .obj().optJSONArray("variables") ?: JSONArray())
    }
    suspend fun reloadSecrets(a: GitHubApi) {
        setSecrets(a.get(
            "/repos/$full/actions/secrets?per_page=100")
            .obj().optJSONArray("secrets") ?: JSONArray())
    }

    SectionLabel("Actions variables")
    if (variables.length() == 0) {
        Text("No variables.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    variables.objects().forEach { v ->
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(v.s("name"), fontWeight = FontWeight.Medium)
                    Text(v.s("value"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = {
                    varName = v.s("name"); varValue = v.s("value")
                }) {
                    Icon(Icons.Outlined.Edit, "Edit variable",
                        Modifier.size(18.dp))
                }
                IconButton(onClick = {
                    run("delete variable") { a ->
                        a.delete("/repos/$full/actions/variables/" +
                            GitHubApi.enc(v.s("name"))).ok()
                        reloadVars(a)
                        "Variable deleted."
                    }
                }) {
                    Icon(Icons.Outlined.Delete, "Delete variable",
                        Modifier.size(18.dp))
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(varName, { varName = it },
                label = { Text("Variable name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(varValue, { varValue = it },
                label = { Text("Value") },
                modifier = Modifier.fillMaxWidth())
            Button(
                enabled = !busy && varName.isNotBlank(),
                onClick = {
                    run("save variable") { a ->
                        val name = varName.trim()
                        val exists = variables.objects()
                            .any { it.s("name") == name }
                        if (exists) {
                            a.patch(
                                "/repos/$full/actions/variables/" +
                                    GitHubApi.enc(name),
                                JSONObject().put("name", name)
                                    .put("value", varValue),
                            ).ok()
                        } else {
                            a.post("/repos/$full/actions/variables",
                                JSONObject().put("name", name)
                                    .put("value", varValue)).ok()
                        }
                        reloadVars(a)
                        varName = ""; varValue = ""
                        "Variable saved."
                    }
                },
            ) { Text("Save variable") }
        }
    }

    SectionLabel("Actions secrets")
    Text(
        "Values are write-only on GitHub; names only are listed. " +
            "New values are sealed-box encrypted in the app.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (secrets.length() == 0) {
        Text("No secrets.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    secrets.objects().forEach { s ->
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.s("name"), fontWeight = FontWeight.Medium)
                    Text("updated " + s.s("updated_at").take(10),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                }
                IconButton(onClick = {
                    run("delete secret") { a ->
                        a.delete("/repos/$full/actions/secrets/" +
                            GitHubApi.enc(s.s("name"))).ok()
                        reloadSecrets(a)
                        "Secret deleted."
                    }
                }) {
                    Icon(Icons.Outlined.Delete, "Delete secret",
                        Modifier.size(18.dp))
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(secretName, { secretName = it },
                label = { Text("Secret name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(secretValue, { secretValue = it },
                label = { Text("Secret value") },
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation())
            Button(
                enabled = !busy && secretName.isNotBlank() &&
                    secretValue.isNotEmpty(),
                onClick = {
                    run("save secret") { a ->
                        val key = a.get(
                            "/repos/$full/actions/secrets/public-key",
                        ).obj()
                        val encrypted = SealedBox.sealBase64(
                            key.s("key"), secretValue)
                        a.put(
                            "/repos/$full/actions/secrets/" +
                                GitHubApi.enc(secretName.trim()),
                            JSONObject()
                                .put("encrypted_value", encrypted)
                                .put("key_id", key.s("key_id")),
                        ).ok()
                        reloadSecrets(a)
                        secretName = ""; secretValue = ""
                        "Secret saved (sealed box)."
                    }
                },
            ) { Text("Save secret") }
        }
    }
}

@Composable
private fun ReleasesSection(
    full: String, releases: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setReleases: (JSONArray) -> Unit,
    saveDownload: (String, ByteArray, String) -> String,
) {
    var showCreate by remember { mutableStateOf(false) }
    var tag by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    OutlinedButton(onClick = { showCreate = !showCreate }) {
        Text("New release")
    }
    if (showCreate) {
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(tag, { tag = it },
                    label = { Text("Tag (e.g. v1.0.0)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(name, { name = it },
                    label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true)
                OutlinedTextField(notes, { notes = it },
                    label = { Text("Notes") },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 80.dp))
                Button(
                    enabled = !busy && tag.isNotBlank(),
                    onClick = {
                        run("create release") { a ->
                            a.post("/repos/$full/releases", JSONObject()
                                .put("tag_name", tag.trim())
                                .put("name", name)
                                .put("body", notes)).obj()
                            setReleases(a.get(
                                "/repos/$full/releases?per_page=30")
                                .arr())
                            showCreate = false; tag = ""
                            "Release created."
                        }
                    },
                ) { Text("Create release") }
            }
        }
    }
    if (releases.length() == 0) {
        Text("No releases.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    releases.objects().forEach { rel ->
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        rel.s("name").ifBlank { rel.s("tag_name") },
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    SmallChip(rel.s("tag_name"))
                    if (rel.optBoolean("prerelease")) {
                        SmallChip("pre")
                    }
                }
                if (rel.s("body").isNotBlank()) {
                    AiMarkdown(rel.s("body").take(4000),
                        MaterialTheme.colorScheme.onSurface)
                }
                rel.optJSONArray("assets")?.objects()
                    ?.forEach { asset ->
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                        ) {
                            Text(asset.s("name"),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f))
                            SmallChip(fmtSize(asset.optLong("size")))
                            IconButton(
                                enabled = !busy,
                                onClick = {
                                    run("download asset") { a ->
                                        val r = a.request("GET",
                                            "/repos/$full/releases" +
                                                "/assets/" +
                                                asset.optLong("id"),
                                            accept =
                                                "application/octet-stream",
                                        ).ok()
                                        "Saved " + saveDownload(
                                            asset.s("name"), r.body,
                                            asset.s("content_type")
                                                .ifBlank {
                                                    "application/" +
                                                        "octet-stream"
                                                })
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Download,
                                    "Download asset",
                                    Modifier.size(18.dp))
                            }
                        }
                    }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            run("source zip") { a ->
                                val r = a.request("GET",
                                    rel.s("zipball_url")).ok()
                                "Saved " + saveDownload(
                                    full.replace('/', '-') + "-" +
                                        rel.s("tag_name") + ".zip",
                                    r.body, "application/zip")
                            }
                        },
                    ) { Text("Source zip") }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            run("delete release") { a ->
                                a.delete("/repos/$full/releases/" +
                                    rel.optLong("id")).ok()
                                setReleases(a.get(
                                    "/repos/$full/releases" +
                                        "?per_page=30").arr())
                                "Release deleted (tag kept)."
                            }
                        },
                    ) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun BranchesSection(
    full: String, branches: JSONArray, busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    setBranches: (JSONArray) -> Unit,
    openFiles: (String) -> Unit,
) {
    var newBranch by remember { mutableStateOf("") }
    var fromSha by remember { mutableStateOf("") }
    if (branches.length() == 0) {
        Text("No branches loaded.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    branches.objects().forEach { b ->
        RelayCard {
            Row(
                Modifier.fillMaxWidth().clickable {
                    openFiles(b.s("name"))
                }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(b.s("name"), fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f))
                SmallChip(b.optJSONObject("commit")
                    ?.s("sha")?.take(7).orEmpty())
                if (b.optBoolean("protected")) SmallChip("protected")
                IconButton(onClick = {
                    run("delete branch") { a ->
                        a.delete("/repos/$full/git/refs/heads/" +
                            GitHubApi.encPath(b.s("name"))).ok()
                        setBranches(a.get(
                            "/repos/$full/branches?per_page=100").arr())
                        "Branch deleted."
                    }
                }) {
                    Icon(Icons.Outlined.Delete, "Delete branch",
                        Modifier.size(18.dp))
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionLabel("Create branch")
            OutlinedTextField(newBranch, { newBranch = it },
                label = { Text("New branch name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(fromSha, { fromSha = it },
                label = { Text("From branch (blank = first listed)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            Button(
                enabled = !busy && newBranch.isNotBlank() &&
                    branches.length() > 0,
                onClick = {
                    run("create branch") { a ->
                        val from = branches.objects().firstOrNull {
                            it.s("name") == fromSha.trim()
                        } ?: branches.objects().first()
                        val sha = from.optJSONObject("commit")
                            ?.s("sha").orEmpty()
                        a.post("/repos/$full/git/refs", JSONObject()
                            .put("ref", "refs/heads/" +
                                newBranch.trim())
                            .put("sha", sha)).obj()
                        setBranches(a.get(
                            "/repos/$full/branches?per_page=100").arr())
                        newBranch = ""
                        "Branch created."
                    }
                },
            ) { Text("Create branch") }
        }
    }
}

@Composable
private fun CommitsSection(commits: JSONArray) {
    if (commits.length() == 0) {
        Text("No commits loaded.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    commits.objects().forEach { c ->
        val commit = c.optJSONObject("commit")
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(commit?.s("message")?.lineSequence()
                    ?.firstOrNull().orEmpty(),
                    fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallChip(c.s("sha").take(7))
                    SmallChip(commit?.optJSONObject("author")
                        ?.s("name").orEmpty())
                    SmallChip(commit?.optJSONObject("author")
                        ?.s("date")?.take(10).orEmpty())
                }
            }
        }
    }
}

@Composable
private fun UserSection(
    login: String, user: JSONObject?, repos: JSONArray,
    busy: Boolean,
    run: (String, suspend (GitHubApi) -> String?) -> Unit,
    openRepo: (String) -> Unit,
) {
    if (user == null) {
        Text("Loading user…",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    RelayCard {
        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(user.s("name").ifBlank { login },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text("@" + login,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (user.s("bio").isNotBlank()) Text(user.s("bio"))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmallChip("repos ${user.optInt("public_repos")}")
                SmallChip("followers ${user.optInt("followers")}")
                SmallChip("following ${user.optInt("following")}")
                if (user.s("location").isNotBlank()) {
                    SmallChip(user.s("location"))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("follow") { a ->
                            a.put("/user/following/$login").ok()
                            "Following @$login"
                        }
                    },
                ) { Text("Follow") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        run("unfollow") { a ->
                            a.delete("/user/following/$login").ok()
                            "Unfollowed @$login"
                        }
                    },
                ) { Text("Unfollow") }
            }
        }
    }
    SectionLabel("Repositories")
    repos.objects().forEach { repo ->
        RepoRow(repo) { openRepo(repo.s("full_name")) }
    }
}

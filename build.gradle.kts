import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations

// Riptide is a patch-based fork: BungeeCord/ is a pinned, untouched submodule, patches/ holds our changes,
// and Riptide-Proxy/ is a generated git repository with one commit per patch.
// BungeeCord is a Maven project, so buildProxy hands the actual build to Maven.

@DisableCachingByDefault(because = "Operates on git repositories and external builds")
abstract class ForkTask : DefaultTask() {
    @get:Inject
    abstract val execOps: ExecOperations

    @get:Internal
    abstract val rootDir: DirectoryProperty

    @get:Internal
    val root: File get() = rootDir.get().asFile

    @get:Internal
    val upstream: File get() = root.resolve("BungeeCord")

    @get:Internal
    val fork: File get() = root.resolve("Riptide-Proxy")

    @get:Internal
    val patches: File get() = root.resolve("patches")

    /** Runs git, streaming its output, and returns the exit code. */
    protected fun gitExit(dir: File, vararg args: String, env: Map<String, String> = emptyMap()): Int = execOps.exec {
        workingDir = dir
        environment(env)
        commandLine(listOf("git") + args)
        isIgnoreExitValue = true
    }.exitValue

    protected fun git(dir: File, vararg args: String) {
        if (gitExit(dir, *args) != 0) throw GradleException("git ${args.joinToString(" ")} failed in $dir")
    }

    /** Runs git and returns its trimmed output, or null if it failed. */
    protected fun gitOutput(dir: File, vararg args: String): String? {
        val out = ByteArrayOutputStream()
        val result = execOps.exec {
            workingDir = dir
            commandLine(listOf("git") + args)
            standardOutput = out
            errorOutput = ByteArrayOutputStream()
            isIgnoreExitValue = true
        }
        return if (result.exitValue == 0) out.toString(Charsets.UTF_8).trim() else null
    }

    protected fun patchFiles(): List<File> =
        patches.listFiles { f -> f.isFile && f.extension == "patch" }.orEmpty().sortedBy { it.name }

    // Without this check, git run in a directory that isn't a repository would act on the outer Riptide repository
    protected fun requireFork() {
        if (!fork.resolve(".git").isDirectory) {
            throw GradleException("${fork.name} has not been generated yet. Run applyPatches first.")
        }
    }

    protected fun operationInProgress(): Boolean =
        listOf("rebase-apply", "rebase-merge", "MERGE_HEAD", "CHERRY_PICK_HEAD").any { fork.resolve(".git/$it").exists() }

    protected fun hasUncommittedChanges(): Boolean = gitOutput(fork, "status", "--porcelain") != ""

    /** Replaces patches/ with the commits currently in the fork. */
    protected fun savePatches() {
        requireFork()
        if (operationInProgress()) throw GradleException("Finish the git operation in progress in ${fork.name} first.")
        if (hasUncommittedChanges()) {
            throw GradleException("${fork.name} has uncommitted changes. Commit them first; each commit becomes one patch.")
        }
        if (gitExit(fork, "merge-base", "--is-ancestor", BASE_REF, "HEAD") != 0) {
            throw GradleException("HEAD of ${fork.name} is not based on the BungeeCord commit the patches were applied to.")
        }
        checkMarkers()

        // Generate into a temporary directory first, so that a failure can't lose the existing patches
        val generated = temporaryDir
        generated.listFiles()?.forEach { it.delete() }
        git(
            fork, "-c", "diff.noprefix=false", "-c", "diff.mnemonicPrefix=false",
            "format-patch", "--quiet", "--no-signature", "--zero-commit", "--full-index", "--no-stat", "-N",
            "-o", generated.path, "$BASE_REF..HEAD"
        )

        patches.mkdirs()
        patchFiles().forEach { it.delete() }
        val files = generated.listFiles().orEmpty()
        files.forEach { it.copyTo(patches.resolve(it.name)) }
        git(fork, "update-ref", SAVED_REF, "HEAD")
        logger.lifecycle("Saved ${files.size} patch(es) to ${patches.name}/")
    }

    /** Fails if a commit adds lines to an upstream file without marking any of them with a Riptide comment. */
    private fun checkMarkers() {
        val upstreamFiles = gitOutput(fork, "-c", "core.quotePath=false", "ls-tree", "-r", "--name-only", BASE_REF)
            ?.lines()?.toSet() ?: throw GradleException("Could not list the BungeeCord files.")
        val commits = gitOutput(fork, "log", "--reverse", "--format=%H %s", "$BASE_REF..HEAD")
            ?: throw GradleException("Could not list the commits in ${fork.name}.")

        val problems = commits.lines().filter { it.isNotEmpty() }.flatMapIndexed { i, line ->
            val subject = line.substringAfter(' ')
            if (subject in UNMARKED_PATCHES) return@flatMapIndexed emptyList()
            unmarkedFiles(line.substringBefore(' ')).filter { it in upstreamFiles }.map { "  ${i + 1} ($subject): $it" }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "These patches change BungeeCord files without a Riptide comment:\n${problems.joinToString("\n")}\n\n" +
                    "Mark changed lines with `// Riptide - <reason>`, or blocks with `// Riptide start - <reason>` and " +
                    "`// Riptide end`. See AGENTS.md. To fix a patch, run editPatch --patch=<number>, then finishEdit."
            )
        }
    }

    /** The files the commit adds lines to, but none with a Riptide comment or inside a marked block. */
    private fun unmarkedFiles(commit: String): List<String> {
        // Whole files as context, because a change can be inside a block marked by an earlier patch
        val diff = gitOutput(
            fork, "-c", "core.quotePath=false", "show", "--format=", "--no-color", "--no-ext-diff", "--no-renames",
            "--diff-filter=M", "--src-prefix=a/", "--dst-prefix=b/", "--unified=1000000", commit
        ) ?: throw GradleException("Could not read commit $commit in ${fork.name}.")

        return diff.split(Regex("^diff --git ", RegexOption.MULTILINE)).drop(1).mapNotNull { file ->
            val lines = file.lines()
            val body = lines.dropWhile { !it.startsWith("@@") }.drop(1)
            var inBlock = false
            var added = false
            var marked = false
            for (line in body) {
                if (line.startsWith("-")) continue
                val marker = MARKER.find(line)
                if (marker?.groupValues?.get(1) == "start") inBlock = true
                if (line.startsWith("+")) {
                    added = true
                    if (inBlock || marker != null) marked = true
                }
                if (marker?.groupValues?.get(1) == "end") inBlock = false
            }
            if (added && !marked) lines.first { it.startsWith("+++ b/") }.removePrefix("+++ b/").trimEnd() else null
        }
    }

    protected companion object {
        /** Subjects of patches which need no Riptide comments. */
        val UNMARKED_PATCHES = setOf("Rebrand to Riptide")

        /** A Riptide comment in Java, XML, or YAML and properties files. */
        val MARKER = Regex("""(?://|/\*|<!--|#)\s*Riptide\b(?: (start|end)\b)?""")

        /** The BungeeCord commit the patches were last applied to. */
        const val BASE_REF = "refs/riptide/base"

        /** The fork commit that patches/ currently represents. */
        const val SAVED_REF = "refs/riptide/saved"
    }
}

abstract class ApplyPatches : ForkTask() {
    @get:Internal
    abstract val force: Property<Boolean>

    @TaskAction
    fun run() {
        if (fork.exists()) {
            requireFork()
            if (!force.get()) checkNothingToLose()
        }

        git(root, "submodule", "update", "--init", upstream.name)

        if (!fork.exists()) {
            // autocrlf off so that sources match upstream exactly, whatever the global git config says
            git(root, "clone", "--quiet", "--no-checkout", "-c", "core.autocrlf=false", upstream.path, fork.path)
            // These commits only exist locally, and signing would prompt for every patch
            git(fork, "config", "commit.gpgsign", "false")
        }

        // --quit rather than --abort, which can fail on a dirty tree; the forced checkout below resets the files
        gitOutput(fork, "am", "--quit")
        gitOutput(fork, "rebase", "--quit")
        git(fork, "fetch", "--quiet", upstream.path, "+HEAD:$BASE_REF")
        gitOutput(fork, "update-ref", "-d", SAVED_REF)
        git(fork, "checkout", "--quiet", "--force", "-B", "master", BASE_REF)
        // The clone made master track the submodule, which a stray pull or push would then act on
        gitOutput(fork, "branch", "--unset-upstream", "master")

        val files = patchFiles()
        if (files.isNotEmpty()) {
            val args = listOf("am", "--3way", "--keep-cr", "--committer-date-is-author-date") + files.map { it.path }
            // With a fixed committer and date the commit hashes, and so the hash in the proxy's version, are the same on
            // every machine. It also means CI needs no git identity.
            val committer = mapOf("GIT_COMMITTER_NAME" to "Riptide", "GIT_COMMITTER_EMAIL" to "riptide@localhost")
            if (gitExit(fork, *args.toTypedArray(), env = committer) != 0) {
                throw GradleException(
                    "A patch did not apply. In ${fork.name}: fix the conflict, `git add` the files, run " +
                        "`git am --continue` until it finishes, then run rebuildPatches."
                )
            }
        }
        git(fork, "update-ref", SAVED_REF, "HEAD")
        logger.lifecycle("Applied ${files.size} patch(es) to ${fork.name}")
    }

    private fun checkNothingToLose() {
        val problem = when {
            operationInProgress() -> "has an unfinished git am, rebase, merge or cherry-pick"
            hasUncommittedChanges() -> "has uncommitted changes"
            gitOutput(fork, "rev-parse", "HEAD") != gitOutput(fork, "rev-parse", "--verify", SAVED_REF) ->
                "has commits that are not saved as patches (run rebuildPatches)"
            else -> return
        }
        throw GradleException("${fork.name} $problem. Applying patches would discard that work; use -Pforce to do it anyway.")
    }
}

abstract class RebuildPatches : ForkTask() {
    @TaskAction
    fun run() = savePatches()
}

abstract class EditPatch : ForkTask() {
    @get:Internal
    @get:Option(option = "patch", description = "Number of the patch to edit, e.g. 2 for 0002-*.patch.")
    abstract val patch: Property<String>

    @TaskAction
    fun run() {
        requireFork()
        if (operationInProgress()) {
            throw GradleException("${fork.name} already has an edit or other git operation in progress. Finish it first.")
        }

        val commits = gitOutput(fork, "log", "--reverse", "--format=%H %s", "$BASE_REF..HEAD").orEmpty().lines().filter { it.isNotEmpty() }
        val list = commits.mapIndexed { i, line -> "  ${i + 1}: ${line.substringAfter(' ')}" }.joinToString("\n")
        if (!patch.isPresent) throw GradleException("Choose a patch with --patch=<number>:\n$list")
        val commit = patch.get().toIntOrNull()?.let { commits.getOrNull(it - 1) }
            ?: throw GradleException("There is no patch '${patch.get()}'. Available patches:\n$list")
        if (hasUncommittedChanges()) throw GradleException("${fork.name} has uncommitted changes. Commit or stash them first.")

        // The chosen commit is the first line of the rebase todo list; mark it "edit" so that git stops there.
        // git runs the editor through its own shell, so sed is available on Windows too.
        val exit = gitExit(
            fork, "-c", "rebase.abbreviateCommands=false", "-c", "rebase.autoSquash=false", "-c", "advice.mergeConflict=false",
            "rebase", "--quiet", "--interactive", "${commit.substringBefore(' ')}^",
            env = mapOf("GIT_SEQUENCE_EDITOR" to "sed -i.bak -e 1s/^pick/edit/")
        )
        if (exit != 0 || !fork.resolve(".git/rebase-merge/amend").exists()) throw GradleException("Could not start editing the patch.")
        logger.lifecycle(
            "\nEditing patch ${patch.get()}: ${commit.substringAfter(' ')}\n" +
                "Change the files in ${fork.name} (no need to commit), then run finishEdit.\n" +
                "To cancel, run `git rebase --abort` in ${fork.name}."
        )
    }
}

abstract class FinishEdit : ForkTask() {
    @TaskAction
    fun run() {
        requireFork()
        val rebase = fork.resolve(".git/rebase-merge")
        if (!rebase.exists()) throw GradleException("No patch is being edited. Run editPatch first.")

        // Staging marks conflicts as resolved, so make sure they really are
        val unresolved = gitOutput(fork, "diff", "--name-only", "--diff-filter=U").orEmpty().lines()
            .filter { it.isNotEmpty() }
            .filter { path -> fork.resolve(path).let { f -> f.isFile && f.readLines().any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") } } }
        if (unresolved.isNotEmpty()) throw GradleException("These files still contain conflict markers:\n  ${unresolved.joinToString("\n  ")}")

        git(fork, "add", "--all")
        // Only amend when stopped at the edited patch. After a conflict HEAD is the previous patch, and --continue commits.
        if (rebase.resolve("amend").exists() && hasUncommittedChanges()) {
            git(fork, "commit", "--quiet", "--amend", "--no-edit")
        }
        if (gitExit(fork, "rebase", "--continue", env = mapOf("GIT_EDITOR" to "true")) != 0) {
            throw GradleException("A later patch conflicts with this edit. Fix the conflict in ${fork.name}, then run finishEdit again.")
        }
        savePatches()
    }
}

abstract class UpdateUpstream : ForkTask() {
    @TaskAction
    fun run() {
        git(root, "submodule", "update", "--init", upstream.name)
        val before = gitOutput(upstream, "rev-parse", "HEAD")
        git(root, "submodule", "update", "--remote", upstream.name)
        // Staged because applyPatches checks out the staged commit
        git(root, "add", upstream.name)
        val changes = gitOutput(upstream, "log", "--oneline", "$before..HEAD").orEmpty()
        logger.lifecycle(if (changes.isEmpty()) "BungeeCord is already up to date" else "New BungeeCord commits:\n$changes\n\nNow run applyPatches.")
    }
}

abstract class BuildProxy : ForkTask() {
    @get:Internal
    abstract val jar: RegularFileProperty

    /** Shown at the end of the proxy's version. BungeeCord uses "unknown" for builds without a number. */
    @get:Internal
    abstract val buildNumber: Property<String>

    @TaskAction
    fun run() {
        requireFork()
        val number = buildNumber.get()
        if (number != "unknown" && number.toIntOrNull() == null) throw GradleException("buildNumber must be a number, not '$number'.")
        val maven = if (System.getProperty("os.name").startsWith("Windows")) listOf("cmd", "/c", "mvn") else listOf("mvn")
        execOps.exec {
            workingDir = fork
            commandLine(maven + listOf("-B", "-T", "1C", "--no-transfer-progress", "-Dbuild.number=$number", "clean", "package"))
        }
        fork.resolve("bootstrap/target/Riptide.jar").copyTo(jar.get().asFile, overwrite = true)
        logger.lifecycle("Built ${jar.get().asFile}")
    }
}

tasks.withType<ForkTask>().configureEach {
    group = "riptide"
    rootDir = layout.projectDirectory
}

tasks.register<ApplyPatches>("applyPatches") {
    description = "Generates Riptide-Proxy from BungeeCord and patches/. Refuses to discard unsaved work unless -Pforce is set."
    force = providers.gradleProperty("force").map { it != "false" }.orElse(false)
}

tasks.register<RebuildPatches>("rebuildPatches") {
    description = "Saves the commits in Riptide-Proxy to patches/. Fails if a changed BungeeCord file has no Riptide comment."
}

tasks.register<EditPatch>("editPatch") {
    description = "Opens an existing patch for editing in Riptide-Proxy: editPatch --patch=<number>."
}

tasks.register<FinishEdit>("finishEdit") {
    description = "Amends the patch opened by editPatch, reapplies the later ones and saves patches/."
}

tasks.register<UpdateUpstream>("updateUpstream") {
    description = "Moves the BungeeCord submodule to the latest upstream commit."
}

tasks.register<BuildProxy>("buildProxy") {
    description = "Builds and tests Riptide-Proxy with Maven and copies the jar to build/libs/Riptide.jar. Set the build number with -PbuildNumber=<number>."
    jar = layout.buildDirectory.file("libs/Riptide.jar")
    buildNumber = providers.gradleProperty("buildNumber").orElse("unknown")
}

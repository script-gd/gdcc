import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

abstract class TrimJustClang : DefaultTask() {
    @get:InputFile
    abstract val sourceJar: RegularFileProperty

    @get:Input
    abstract val host: Property<String>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun trim() {
        val root = "META-INF/justclang/"
        val index = root + "bundle.index"
        val native = root + "native/"
        val hostId = host.get()
        val prefix = "$native$hostId/"
        ZipFile(sourceJar.get().asFile).use { source ->
            val lines = source.getInputStream(requireNotNull(source.getEntry(index))).bufferedReader().readLines()
            check(lines.firstOrNull() == "justclang-bundle\t1") { "Unsupported JustClang bundle format" }
            val selected = checkNotNull(lines.singleOrNull { it.startsWith("native\t$hostId\t") }) {
                "Expected one native entry for $hostId"
            }
            val library = prefix + selected.split('\t')[2] + ".xz"
            check(source.getEntry(library) != null && source.getEntry(root + "resources.xz") != null) {
                "Missing JustClang payload for $hostId"
            }
            val filtered = lines.filter { !it.startsWith("native\t") || it == selected }
            ZipOutputStream(outputJar.get().asFile.outputStream().buffered()).use { out ->
                for (entry in source.entries()) {
                    val name = entry.name
                    if (name.startsWith(native) && !name.startsWith(prefix)) continue
                    // Reuse sizes and CRC only for unchanged STORED entries. Deflated sizes can change.
                    val target = if (name != index && entry.method == ZipEntry.STORED) ZipEntry(entry)
                    else ZipEntry(name).apply { time = entry.time }
                    check(!name.endsWith(".xz") || target.method == ZipEntry.STORED)
                    out.putNextEntry(target)
                    if (name == index) out.write(filtered.joinToString("\n", postfix = "\n").toByteArray())
                    else source.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
    }
}

val runtime: FileCollection = configurations.getByName("runtimeClasspath")
val compiler: FileCollection = runtime.filter { it.name.startsWith("justclang-") && it.extension == "jar" }
val platforms: Map<String, String> = mapOf(
    "LinuxX86_64" to "linux-x64", "LinuxAarch64" to "linux-aarch64",
    "WindowsX86_64" to "windows-x64", "WindowsAarch64" to "windows-aarch64",
    "MacosX86_64" to "macos-x64", "MacosAarch64" to "macos-aarch64"
)

fun registerLibs(suffix: String, classifier: String, libs: FileCollection): TaskProvider<Zip> =
    tasks.register<Zip>("packageLibs$suffix") {
        group = "distribution"
        archiveBaseName.set(project.name)
        archiveVersion.set(project.version.toString())
        archiveClassifier.set(classifier)
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        from(libs) { into("lib") }
        doLast {
            // Keep the universal archive below the legacy installer's 128 MiB limit.
            val limit = if (suffix.isEmpty()) 128 * 1024 * 1024 - 1 else 40_000_000
            check(archiveFile.get().asFile.length() <= limit) { "$classifier exceeds download budget" }
        }
    }

val packages: List<TaskProvider<Zip>> = platforms.map { (suffix, platform) ->
    val trim = tasks.register<TrimJustClang>("trimJustClang$suffix") {
        val jar = compiler.singleFile
        sourceJar.set(jar)
        // Release assets use aarch64, but the bundle index uses arm64.
        host.set(platform.replace("aarch64", "arm64"))
        outputJar.set(layout.buildDirectory.file("justclang/$platform/${jar.name}"))
    }
    registerLibs(suffix, "libs-$platform", runtime - compiler + files(trim))
}
val universal: TaskProvider<Zip> = registerLibs("", "libs", runtime)
tasks.register("packageAllLibs") {
    group = "distribution"
    dependsOn(packages, universal)
}

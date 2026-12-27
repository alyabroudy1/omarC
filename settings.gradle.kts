rootProject.name = "CloudstreamPlugins"

// This file sets what projects are included.
// All new projects should get automatically included unless specified in the "disabled" variable.

val disabled = listOf<String>("ExampleProvider", "re-3arabi", "CimanowProvider", "YoutubeProvider")

File(rootDir, ".").eachDir { dir ->
    if (!disabled.contains(dir.name) && File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory }?.forEach { block(it) }
}

// To only include a single project, comment out the previous lines (except the first one), and include your plugin like so:
include("SyriaLiveProvider")
include("TukTukcimaProvider")
include("CimawbasProvider")
include("WecimaProvider")
include(":MyCimaProvider")
include(":MyCimaCloneProvider")
include(":QfilmProvider")
include(":EgyBestProvider")
include(":MovizlandProvider")
include(":Cima4uProvider")
include("KooraLiveProvider")
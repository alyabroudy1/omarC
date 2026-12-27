version = 1

// Include shared source directory
android {
    namespace = "com.cima4u"
    sourceSets {
        getByName("main") {
            kotlin.srcDir("../shared/src/main/kotlin")
        }
    }
}

dependencies {
    implementation("org.mozilla:rhino:1.7.14")
}

cloudstream {
    authors = listOf("omarC")
    language = "ar"
    status = 3 // Beta
    tvTypes = listOf("TvSeries", "Movie", "Anime")
    iconUrl = "https://www.google.com/s2/favicons?domain=cimaa4u.live&sz=%size%"
}

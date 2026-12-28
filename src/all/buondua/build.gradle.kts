import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Buon Dua"
    versionCode = 14
    contentWarning = ContentWarning.NSFW

    source {
        lang = "all"
        baseUrl = "https://buondua.com"
    }
}

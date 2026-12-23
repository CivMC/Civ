plugins {
    alias(libs.plugins.paper.userdev)
}

version = "0.1.0-SNAPSHOT"

dependencies {
    paperweight {
        paperDevBundle(libs.versions.paper)
    }

    compileOnly(project(":plugins:civmodcore-paper"))
    compileOnly(project(":plugins:namelayer-paper"))
    compileOnly(project(":plugins:exilepearl-paper"))
    compileOnly(project(":plugins:civchat2-paper"))

    compileOnly(files("../../ansible/src/paper-plugins/DiscordSRV-Build-1.30.4.jar"))
}

plugins {
    alias(libs.plugins.shadow)
}

version = "1.0.0"

dependencies {
    implementation(libs.jooq)
    compileOnly(libs.paper.api)
    compileOnly(project(":plugins:civmodcore-paper"))
    compileOnly(project(":plugins:citadel-paper"))
    compileOnly(project(":plugins:bastion-paper"))
    compileOnly(project(":plugins:combattagplus-paper"))
    compileOnly(project(":plugins:namelayer-paper"))
    compileOnly(project(":plugins:exilepearl-paper"))
    compileOnly(libs.luckperms.api)
    api(project(":libraries:name-api"))
    compileOnly(libs.worldedit)
    compileOnly(files("../../ansible/src/paper-plugins/BreweryX-3.6.3.jar"))
}

tasks.shadowJar {
    relocate("org.jooq", "net.civmc.zorweth.repack.jooq")
    relocate("org.reactivestreams", "net.civmc.zorweth.repack.reactivestreams")
    relocate("io.r2dbc", "net.civmc.zorweth.repack.r2dbc")
}

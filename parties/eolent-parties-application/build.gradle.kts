plugins { id("eolent.kotlin-library") }

description = "Eolent Parties module, application layer: the use cases and the store ports."

dependencies {
    api(project(":parties:eolent-parties-domain"))
    api(project(":parties:eolent-parties-contracts"))
    api(libs.eolent.kernel)
}

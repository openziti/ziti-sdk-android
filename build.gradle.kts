/*
 * Copyright (c) 2018-2021 NetFoundry Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

plugins {
    alias(libs.plugins.nexus.publish)

    alias(libs.plugins.android.lib) apply false
    alias(libs.plugins.android.app) apply false
    // the Kotlin compiler for AGP's built-in Kotlin support: it must read the metadata of the Ziti SDK
    alias(libs.plugins.kotlin.android) apply false
}

// version and git details (gitVersion, gitCommit, gitBranch, gitDirty), see the script for the rules
apply(from = "gradle/git-version.gradle.kts")

// read here: inside a task's configuration block, extra would be the task's own
val gitVersion = extra["gitVersion"] as String
val gitCommit = extra["gitCommit"] as String
val gitBranch = extra["gitBranch"] as String
val gitDirty = extra["gitDirty"] as Boolean

// prints the computed version and git details, the release workflow runs it to record what is being published
tasks.register("showInfo") {
    description = "Prints the version and git details of this build."
    group = "help"
    // local copies: the action must not hold on to the build script for the configuration cache
    val info = mapOf("Version" to gitVersion, "Branch" to gitBranch, "Commit" to gitCommit, "Dirty" to gitDirty)
    doLast {
        info.forEach { (name, value) -> println("$name: $value") }
    }
}

group = "org.openziti"
version = gitVersion

subprojects {
    group = rootProject.group
    version = rootProject.version

    // a local copy: the closure must not hold on to the build script for the configuration cache
    val dirty = rootProject.extra["gitDirty"] as Boolean
    tasks.withType<PublishToMavenRepository>().configureEach {
        onlyIf { !dirty }
    }
}

nexusPublishing {
    repositories {
        sonatype {
            nexusUrl.set(uri("https://ossrh-staging-api.central.sonatype.com/service/local/"))
            snapshotRepositoryUrl.set(uri("https://central.sonatype.com/repository/maven-snapshots/"))
        }
    }
}

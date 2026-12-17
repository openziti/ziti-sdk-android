/*
 * Copyright (c) 2018-2021 NetFoundry, Inc.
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

// applied to the publishing module from its build script

apply(plugin = "signing")

plugins.withType<MavenPublishPlugin>().all {
    val pubExt = project.extensions.getByType<PublishingExtension>()
    pubExt.publications.withType<MavenPublication>().all {
        val pub = this

        if (rootProject.hasProperty("signingKey")) {
            val signingKey = project.findProperty("signingKey") as String?
            val signingPassword = project.findProperty("signingPassword") as String?
            project.extensions.configure<SigningExtension> {
                useInMemoryPgpKeys(signingKey, signingPassword)
                sign(pub)
            }
        }

        pom {
            name = project.name
            url = "https://github.com/openziti/ziti-sdk-android"
            description = project.description

            licenses {
                license {
                    name = "The Apache Software License, Version 2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    distribution = "repo"
                }
            }

            developers {
                developer {
                    id = "devs"
                    name = "OpenZiti Development Team"
                    email = "developers@openziti.org"
                }
            }

            scm {
                connection = "scm:git:https://github.com/openziti/ziti-sdk-android.git"
                developerConnection = "scm:git:ssh://git@github.com/openziti/ziti-sdk-android.git"
                url = "https://github.com/openziti/ziti-sdk-android"
            }
        }
    }
}

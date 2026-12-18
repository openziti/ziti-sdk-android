/*
 * Copyright (c) 2018-2026 NetFoundry Inc.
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

package org.openziti.android

import android.app.Application
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class InitTest {

    private lateinit var app: Application
    private lateinit var keyStore: KeyStore

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        cleanup()

        // an identity in the key store; its controller is never reached, loading it needs no network
        addIdentity(GOOD)
    }

    private fun addIdentity(alias: String) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
        }.generateKeyPair()
    }

    /**
     * Adds an identity the SDK fails to load: its alias has no identity name.
     * The SDK loads the identities in key store order, so [GOOD] is loaded before it fails.
     */
    private fun addBadIdentity() {
        addIdentity(BAD)
        val aliases = keyStore.aliases().toList()
        assertTrue("key store order: $aliases", aliases.indexOf(GOOD) < aliases.indexOf(BAD))
    }

    @After
    fun cleanup() {
        org.openziti.Ziti.getContexts().toList().forEach { org.openziti.Ziti.removeContext(it) }
        keyStore.aliases().toList().filter { it.startsWith("ziti:") }.forEach { keyStore.deleteEntry(it) }
    }

    @Test
    fun initAgainKeepsTheLoadedIdentities() {
        Ziti.init(app, false)
        val ctx = org.openziti.Ziti.getContexts().single()

        // what an activity does when it is recreated, on rotation for example
        Ziti.init(app, false)
        assertSame(ctx, org.openziti.Ziti.getContexts().single())
    }

    @Test
    fun initLoadsTheIdentitiesBeforeOneThatFails() {
        addBadIdentity()

        Ziti.init(app, false)
        org.openziti.Ziti.getContexts().single()
    }

    @Test
    fun initAgainAfterAFailedLoadKeepsTheLoadedIdentities() {
        addBadIdentity()

        runCatching { Ziti.init(app, false) }
        val ctx = org.openziti.Ziti.getContexts().single()

        runCatching { Ziti.init(app, false) }
        assertSame(ctx, org.openziti.Ziti.getContexts().single())
    }

    @Test
    fun deleteRemovesAnIdentityLoadedBeforeOneThatFails() {
        addBadIdentity()

        Ziti.init(app, false)
        Ziti.deleteIdentity(org.openziti.Ziti.getContexts().single())
        assertFalse(keyStore.containsAlias(GOOD))
    }

    private companion object {
        const val GOOD = "ziti://localhost:9/init-test"
        const val BAD = "ziti://zzz:9"
    }
}

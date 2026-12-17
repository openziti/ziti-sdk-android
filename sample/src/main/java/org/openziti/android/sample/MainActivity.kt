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

package org.openziti.android.sample

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.openziti.android.Ziti
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class MainActivity : AppCompatActivity() {

    private lateinit var client: OkHttpClient

    private val fab: FloatingActionButton get() = findViewById(R.id.fab)
    private val resultText: TextView get() = findViewById(R.id.result_text)

    // Ziti.init() posts the "not enrolled" notification, so it runs once the user has answered
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { initZiti() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))

        fab.setOnClickListener {
            loadData()
        }

        val ask = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (ask && savedInstanceState == null) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            initZiti()
        }
    }

    private fun initZiti() {
        Ziti.init(this, false)

        // names of Ziti services resolve to addresses that Ziti's socket factory connects to
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                listOf(Ziti.getDnsResolver().resolve(hostname) ?: InetAddress.getByName(hostname))
        }

        client = OkHttpClient.Builder()
            .socketFactory(Ziti.getSocketFactory())
            .sslSocketFactory(Ziti.getSSLSocketFactory(), getTrustManager())
            .dns(dns)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    private fun loadData() {
        if (!::client.isInitialized) return

        val request = Request.Builder()
            .url("http://wttr.ziti/Rochester?format=3")
            .header("host", "wttr.in")
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w("sample", "request failed: $e", e)
                showEx(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // reading the body can still fail; OkHttp only logs what onResponse throws
                val body = try {
                    response.use {
                        if (it.isSuccessful) it.body.string() else "HTTP ${it.code}"
                    }
                } catch (e: IOException) {
                    Log.w("sample", "reading the response failed: $e", e)
                    showEx(e)
                    return
                }
                resultText.post {
                    resultText.text = body
                }
            }
        })
    }

    private fun showEx(ex: Throwable) {
        fab.post {
            Snackbar.make(fab, ex.localizedMessage ?: ex.toString(), Snackbar.LENGTH_LONG)
                .setAction("Dismiss", null).show()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_enroll -> {
                // the same screen the "not enrolled" notification opens
                startActivity(Ziti.getEnrollmentIntent())
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun getTrustManager(): X509TrustManager {
        val ks: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
        }
        val tmf: TrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())

        tmf.init(ks)

        return tmf.trustManagers[0] as X509TrustManager
    }
}

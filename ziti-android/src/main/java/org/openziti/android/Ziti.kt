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

package org.openziti.android

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.util.Base64
import android.widget.Toast
import android.widget.Toast.LENGTH_LONG
import androidx.core.content.FileProvider
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.openziti.IdentityConfig
import org.openziti.ZitiContext
import org.openziti.net.dns.DNSResolver
import org.openziti.util.DebugInfoProvider
import org.openziti.util.Logged
import org.openziti.util.Version
import org.openziti.util.ZitiLog
import org.openziti.util.readKey
import java.io.ByteArrayInputStream
import java.io.PrintWriter
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext

/**
 *
 */
@SuppressLint("StaticFieldLeak")
object Ziti: CoroutineScope, Logged by ZitiLog() {

    sealed class IdentityEvent(val name: String)
    class IdentityRemoved(name: String): IdentityEvent(name)
    class IdentityAdded(name: String): IdentityEvent(name)


    private val supervisor = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = Dispatchers.IO + supervisor

    internal val Impl = org.openziti.Ziti
    internal var enrollmentClass: Class<out Activity> = EnrollmentActivity::class.java

    const val Ziti = "Ziti"
    const val ZitiNotificationChannel = "Ziti"

    lateinit var app: Application
    private val identityEvent = MutableLiveData<IdentityEvent>()

    lateinit var zitiPref: SharedPreferences
    lateinit var keyStore: KeyStore
    var currentActivity: Activity? = null

    /**
     * What is known about a loaded identity: its name (the last part of its key store alias),
     * the key store alias, if it is kept in the key store, and the job that stores its enabled state.
     *
     * A [ZitiContext] does not tell where it came from, and its name is only known after
     * it has authenticated, so this is tracked here.
     */
    private class TrackedIdentity(val name: String, val alias: String?, val statusJob: Job)

    private val tracked = ConcurrentHashMap<ZitiContext, TrackedIdentity>()

    @JvmStatic
    fun getDnsResolver(): DNSResolver = Impl.getDNSResolver()

    private var started = false

    /**
     * Loads the identities from the key store, or posts the "not enrolled" notification when there are none.
     * Activities can call it in every `onCreate`: the identities are only loaded while none of them is.
     * An identity added with [enrollZiti] is loaded when it is enrolled. An identity the app writes into the key store
     * itself is not loaded by a later call while any identity is loaded, only on the next start of the process.
     * An identity that fails to load is logged and skipped, together with the identities the SDK would load after it.
     */
    @JvmStatic
    @Synchronized
    fun init(ctx: Context, seamless: Boolean = true) {
        if (!started) {
            start(ctx)
            started = true
        }

        if (tracked.keys.any { it in Impl.getContexts() }) {
            d("identities are already loaded")
            return
        }

        // the SDK loads an identity for each of these, in this order, and stops at the first one it fails to load
        val aliases = keyStore.aliases().toList().filter { isZitiAlias(it) }
        val loadedBefore = Impl.getContexts().toSet()
        val error = runCatching { Impl.init(keyStore, seamless) }.exceptionOrNull()

        val loaded = Impl.getContexts().filter { it !in loadedBefore }
        if (error != null) {
            e("failed to load identity[${aliases.getOrNull(loaded.size)}], the identities after it are not loaded", error)
        }
        val matched = if (error == null) loaded.size == aliases.size else loaded.size < aliases.size
        if (!matched) {
            w("loaded ${loaded.size} identities for ${aliases.size} key store entries, can not tell which is which")
        }
        for ((i, c) in loaded.withIndex()) {
            track(c, aliases.getOrNull(i).takeIf { matched })
        }

        if (Impl.getContexts().isEmpty()) {
            val builder =
                Notification.Builder(app, ZitiNotificationChannel)

            val notification = builder
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Ziti Status")
                .setContentText("Application is not enrolled with Ziti Network")
                .setContentIntent(
                    PendingIntent.getActivity(
                        app, 0x7171, getEnrollmentIntent(),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .build()

            app.getSystemService(NotificationManager::class.java)?.apply {
                if (!areNotificationsEnabled()) {
                    w("not enrolled, and notifications are blocked: request POST_NOTIFICATIONS or start getEnrollmentIntent()")
                }
                notify(null, 0x2171, notification)
            }
        }
    }

    private fun start(ctx: Context) {
        this.app = ctx.applicationContext as Application

        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(ZitiNotificationChannel, Ziti, NotificationManager.IMPORTANCE_HIGH)
        )

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {
                currentActivity = activity
            }

            override fun onActivityPaused(activity: Activity) {
                if (activity == currentActivity) currentActivity = null
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity == currentActivity) currentActivity = null
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        val appId = app.packageName
        val appVer = getAppVersion()
        org.openziti.Ziti.setApplicationInfo(appId, appVer)

        keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)

        zitiPref = app.getSharedPreferences("ziti", Context.MODE_PRIVATE)
    }

    fun identityEvents(): LiveData<IdentityEvent> = identityEvent

    fun deleteIdentity(ctx: ZitiContext) {
        val id = tracked.remove(ctx)
        id?.statusJob?.cancel()

        val name = id?.name ?: ctx.name()
        Impl.removeContext(ctx)
        identityEvent.postValue(IdentityRemoved(name))
        zitiPref.edit().remove("$name.enabled").apply()

        val idAlias = id?.alias
        if (idAlias == null) {
            w("identity[$name] is not in the key store, nothing to remove")
            return
        }

        for(a in keyStore.aliases().toList()) {

            if (keyStore.isKeyEntry(a)) {
                if (a == idAlias) {
                    i("removing key entry $a")
                    keyStore.deleteEntry(a)
                }
            } else if (keyStore.isCertificateEntry(a)) {
                // CA certificates: stored with the identity, or by an older version under the identity name
                if (a.startsWith("$idAlias-ca-") || a.startsWith("ziti:$name")) {
                    i("removing certificate entry $a")
                    keyStore.deleteEntry(a)
                }
            }
        }
    }

    fun enrollZiti(jwtUri: Uri) {
        app.contentResolver.openInputStream(jwtUri)?.use {
            enrollZiti(it.readBytes())
        }
    }

    fun enrollZiti(jwt: ByteArray) {
        Thread {
            try {
                val name = enroll(String(jwt, Charsets.UTF_8).trim())
                showResult("Enrollment Success!!", null)
                identityEvent.postValue(IdentityAdded(name))
            } catch (ex: Exception) {
                e("failed to enroll", ex)
                showResult("Enrollment Failed", ex)
            }
        }.start()
    }

    /**
     * Enrolls the identity, keeps it in the Android key store, and loads it.
     * Talks to the controller, so it can not be called on the main thread.
     *
     * @return the name of the new identity
     */
    internal fun enroll(jwt: String): String {
        val cfg = Impl.createEnrollment(jwt).enroll()

        val name = jwtSubject(jwt) ?: "ziti-sdk"
        val alias = identityAlias(cfg, name)
        storeIdentity(cfg, alias)

        // the key store is read again on the next start; until then the identity is loaded from its configuration
        val ctx = Impl.newContext(cfg)
        track(ctx, alias)
        return name
    }

    /**
     * Applies the enabled state saved for the identity, and keeps saving it.
     */
    private fun track(ctx: ZitiContext, alias: String?) {
        // the context name is not known until the identity is authenticated
        val name = alias?.let { aliasName(it) } ?: ctx.name()

        ctx.setEnabled(zitiPref.getBoolean("$name.enabled", true))
        val job = launch {
            ctx.statusUpdates().collect {
                val on = it != ZitiContext.Status.Disabled
                zitiPref.edit()
                    .putBoolean("$name.enabled", on)
                    .apply()
            }
        }
        tracked[ctx] = TrackedIdentity(name, alias, job)
    }

    private fun isZitiAlias(alias: String) =
        keyStore.isKeyEntry(alias) && runCatching { URI.create(alias).scheme == "ziti" }.getOrDefault(false)

    // key store aliases of identities are ziti://controller_host:controller_port/name, as the SDK expects them
    private fun identityAlias(cfg: IdentityConfig, name: String): String {
        val ctrl = URI.create(cfg.controller)
        val port = if (ctrl.port == -1) 443 else ctrl.port
        return "ziti://${ctrl.host}:$port/${URLEncoder.encode(name, Charsets.UTF_8.name())}"
    }

    private fun aliasName(alias: String) =
        URLDecoder.decode(URI.create(alias).rawPath.substring(1), Charsets.UTF_8.name())

    // the name of the identity, as the enrollment token has it
    private fun jwtSubject(jwt: String): String? = runCatching {
        val payload = Base64.decode(jwt.split(".")[1], Base64.URL_SAFE)
        JSONObject(String(payload, Charsets.UTF_8)).getString("sub")
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * Moves the identity key into the key store, where it can only be used for signing, and not read out.
     */
    private fun storeIdentity(cfg: IdentityConfig, alias: String) {
        val key = readKey(StringReader(cfg.id.key!!.removePrefix("pem:")))
        val chain = readCerts(cfg.id.cert!!)
        val ca = readCerts(cfg.id.ca)

        val protection = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            // TLS signs with SHA-2, or with a digest computed before the key is used
            .setDigests(
                KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512
            ).apply {
                if (key.algorithm == "RSA") {
                    setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                }
            }.build()

        try {
            keyStore.setEntry(alias, KeyStore.PrivateKeyEntry(key, chain.toTypedArray()), protection)
            for (c in ca) {
                keyStore.setCertificateEntry("$alias-ca-${c.serialNumber}", c)
            }
        } catch (ex: Exception) {
            // do not leave half of an identity behind
            keyStore.aliases().toList().filter { it == alias || it.startsWith("$alias-ca-") }
                .forEach { keyStore.deleteEntry(it) }
            throw ex
        }
    }

    private fun readCerts(pem: String): List<X509Certificate> =
        CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(pem.removePrefix("pem:").toByteArray()))
            .filterIsInstance<X509Certificate>()

    fun showResult(str: String, ex: Exception?) {
        Handler(app.mainLooper).post {
            if (ex != null) {
                Toast.makeText(app, "${str} : ${ex.localizedMessage}", LENGTH_LONG).show()
            } else {
                Toast.makeText(app, str, LENGTH_LONG).show()
                app.getSystemService(NotificationManager::class.java)?.cancel(null, 0x2171)
            }
        }
    }

    fun sendFeedbackIntent() = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_EMAIL, arrayOf("developers@openziti.org"))
        putExtra(Intent.EXTRA_SUBJECT, app.getString(R.string.supportEmailSubject))

        val identities = Impl.getContexts()
        val ids = if (identities.isEmpty()) {
            "no enrollments"
        } else {
            identities.joinToString(separator = "\n") {
                "\t${it} - ${it.getStatus()}"
            }
        }

        val bodyString = """
                        |Device:          ${Build.MODEL} (${Build.MANUFACTURER})
                        |Android Version: ${Build.VERSION.RELEASE}
                        |Android-SDK:     ${Build.VERSION.SDK_INT}
                        |Ziti Version:    ${BuildConfig.ZITI_VERSION}(${Version.revision})
                        |App:             ${app.packageName}
                        |App Version:     ${getAppVersion()}
                        |
                        |Enrollments:
                        |${ids}
                        |""".trimMargin()

        putExtra(Intent.EXTRA_TEXT, bodyString)

        val logDir = app.externalCacheDir!!.resolve("logs")
        logDir.mkdirs()

        val logFile = logDir.resolve("log.zip")
        val zip = ZipOutputStream(logFile.outputStream())
        val writer = zip.writer()

        val infoProviders = ServiceLoader.load(DebugInfoProvider::class.java)
        for (p in infoProviders) {
            for (name in p.names()) {
                zip.putNextEntry(ZipEntry(name))
                p.runCatching { dump(name, writer) }
                    .onFailure {
                        writer.appendLine()
                        writer.appendLine("== WARNING ==")
                        writer.appendLine("Provider[${p.javaClass.name}] has thrown an exception[$it]")
                        it.printStackTrace(PrintWriter(writer))
                    }
                writer.flush()
            }
        }

        zip.finish()
        zip.flush()
        zip.close()

        putExtra(
            Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                app,
                "${app.packageName}.provider", logFile
            )
        )
    }

    @JvmStatic
    fun getEnrollmentIntent() = Intent(app, enrollmentClass)

    @JvmStatic
    fun setEnrollmentActivity(cls: Class<out Activity>) {
        enrollmentClass = cls
    }

    fun identities() = Impl.identityEvents()

    @JvmStatic
    fun getSocketFactory() = Impl.getSocketFactory()

    @JvmStatic
    fun getSSLSocketFactory() = Impl.getSSLSocketFactory()

    fun getAppVersion(): String {
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        return packageInfo.versionName ?: ""
    }
}
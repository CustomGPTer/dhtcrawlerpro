// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Application
import android.app.NotificationManager

/** Includes launches that start with a boot receiver or a restarted service. */
class ProApplication : Application() {
    var cacheClean=true
        private set
    override fun onCreate(){
        super.onCreate()
        cacheClean=Exporter.cleanup(this)
        val nm=getSystemService(NotificationManager::class.java)
        runCatching {
            nm.activeNotifications.filter{it.notification.channelId=="alerts" && it.tag==null}
                .forEach{nm.cancel(it.id)}
        }
    }
}

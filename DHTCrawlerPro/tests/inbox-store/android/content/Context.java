// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package android.content;
import java.io.File;
/** Test stand-in for the parts of Context the holding store and key code use. */
public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public abstract File getFilesDir();
    public abstract File getDatabasePath(String name);
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public Context getApplicationContext() { return this; }
}

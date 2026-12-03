# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Keep the exact JNI bridge entry points and event callback invoked from libtotaldrop_wear_jni.so.

-keep class app.totaldrop.wear.NativeWearBridge {
    native <methods>;
}

-keep interface app.totaldrop.wear.WearNativeEventSink {
    public void onEventJson(java.lang.String);
}

-keep class * implements app.totaldrop.wear.WearNativeEventSink {
    public void onEventJson(java.lang.String);
}

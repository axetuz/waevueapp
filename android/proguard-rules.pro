# Names stay: the code is short and the error logs of the app remain readable.
-dontobfuscate

# libwaevue.so finds these by name (backend/bridge_android.c).
-keep class app.waevue.demo.Engine { native <methods>; }
-keep class app.waevue.demo.TunnelService { static boolean protectSocket(int); }

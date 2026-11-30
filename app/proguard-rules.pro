# Aturan R8 uiCam (CameraX dan Compose membawa consumer rules sendiri)
-dontwarn androidx.camera.extensions.**
-dontwarn androidx.camera.**
# Jalur C ultrawide memanggil Camera2Interop.Extender.setPhysicalCameraId lewat refleksi
-keep class androidx.camera.camera2.interop.Camera2Interop$Extender { *; }
# Rotasi output efek OpenGL dibaca lewat refleksi
-keep class androidx.camera.core.SurfaceOutput { *; }
-keep class * implements androidx.camera.core.SurfaceOutput { *; }
-dontwarn com.google.mlkit.**

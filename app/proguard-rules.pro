# Adapted from JulioFerrero/pocket-foundry@7bb35b37 (app/proguard-rules.pro), GPL-3.0.
# Keep readable stack traces in local Logs without a mapping file.
-dontobfuscate

# JNI entry points called from native libSDL3.so, libmojoexec.so, and libfactorio_app.so.
-keep class git.mojo.sdl.** { *; }
-keep class git.artdeell.mojoexec.** { *; }
-keep class io.github.cozmicat123.factorio.core.runtime.FactorioNative { *; }
-keep class io.github.cozmicat123.factorio.core.system.NativeXz { *; }

# Keep XML-inflated MojoLauncher UI widgets and Preference fragments under R8 minification.
-keep class io.github.cozmicat123.factorio.ui.** { *; }

# commons-compress optional zstd codec is unused (.tar.xz and .zip only).
-dontwarn com.github.luben.zstd.**

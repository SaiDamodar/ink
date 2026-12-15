package com.miui.penengine.facade.algorithm

import android.content.res.AssetManager

/**
 * Mirrors Notewise's `com.miui.penengine.facade.algorithm.JNIPathEstimateInterface` exactly —
 * package, class name and these four native signatures are fixed by what's baked into
 * `libestimate_interface.so` (JNI export names `Java_com_miui_penengine_facade_algorithm_
 * JNIPathEstimateInterface_*`, confirmed with `readelf --dyn-syms`). The .so itself is copied
 * unmodified from Notewise v4.0.4 into app/src/main/jniLibs/arm64-v8a/, and its model blob into
 * assets/predict/estimate.hdb.
 *
 * The .so is a thin shim: it `dlopen()`s the real engine, `libtflite_interface_wrap.touch.so`,
 * which HyperOS ships system-side only on genuine Xiaomi pen-engine hardware (confirmed via
 * `strings` on the .so — it links libdl/dlopen/dlsym, not TFLite itself). On any other device
 * `init`/`runModel` are expected to no-op, throw, or return null — see Prediction.kt for the
 * try/catch(Throwable) + isEstimateSystemSoEnable() gate this requires.
 */
internal object JNIPathEstimateInterface {
    init { System.loadLibrary("estimate_interface") }

    @JvmStatic external fun init(assets: AssetManager, path: String, mode: Int, verbose: Boolean): Int
    @JvmStatic external fun isEstimateSystemSoEnable(): Boolean
    @JvmStatic external fun runModel(input: FloatArray, outCount: Int, mode: Int): FloatArray?
}

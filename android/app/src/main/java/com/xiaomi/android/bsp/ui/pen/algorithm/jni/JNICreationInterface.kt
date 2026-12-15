package com.xiaomi.android.bsp.ui.pen.algorithm.jni

import android.content.res.AssetManager

/**
 * Package, class and signatures are fixed by the JNI export names in Mi Canvas's `libcreation_interface.so`
 * (com.miui.creation 3.0.9; `Java_com_xiaomi_android_bsp_ui_pen_algorithm_jni_JNICreationInterface_*`). Only the
 * one-stroke shape recogniser is bound; the engine is `libnotes_algorithm.so` + `libtensorflowlite.xiaomi.so`,
 * model at assets/one/one_model.tflite (path baked into the native code). See MICANVAS_MAP.md.
 */
internal object JNICreationInterface {
    init { System.loadLibrary("creation_interface") }

    @JvmStatic external fun nativeOneStrokeModelInit(mode: Int, assets: AssetManager, path: String?): Long
    @JvmStatic external fun nativeGetOneVersion(): String?
    @JvmStatic external fun nativeRecognizeOne(xs: FloatArray, ys: FloatArray, alpha8: ByteArray, w: Int, h: Int, handle: Long): FloatArray?
}

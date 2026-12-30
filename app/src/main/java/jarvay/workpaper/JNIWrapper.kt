package jarvay.workpaper

import jarvay.workpaper.rust.BitmapProcessor

class JNIWrapper {
    companion object {
        // Use the BitmapProcessor from the workpaper-lib module
        @JvmStatic
        fun blur(bitmap: android.graphics.Bitmap, radius: Int): android.graphics.Bitmap {
            return BitmapProcessor.blur(bitmap, radius)
        }

        @JvmStatic
        fun noise(bitmap: android.graphics.Bitmap, percent: Int): android.graphics.Bitmap {
            return BitmapProcessor.noise(bitmap, percent)
        }

        @JvmStatic
        fun effect(
            bitmap: android.graphics.Bitmap,
            brightness: Int,
            contrast: Int,
            saturation: Int
        ): android.graphics.Bitmap {
            return BitmapProcessor.effect(bitmap, brightness, contrast, saturation)
        }
    }
}
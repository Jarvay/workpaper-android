use jni::JNIEnv;
use jni::objects::{JClass, JObject, JValue};
use jni::sys::{jboolean, jint, jobject, jstring, JNIEnv as RawJNIEnv};
use std::ffi::c_void;

use crate::Bitmap;

#[repr(C)]
struct AndroidBitmapInfo {
    flags: u32,
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
}

const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;

#[link(name = "android")]
extern "C" {
    fn AndroidBitmap_getInfo(
        env: *mut RawJNIEnv,
        bitmap: jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;
    fn AndroidBitmap_lockPixels(
        env: *mut RawJNIEnv,
        bitmap: jobject,
        pixels: *mut *mut c_void,
    ) -> i32;
    fn AndroidBitmap_unlockPixels(env: *mut RawJNIEnv, bitmap: jobject) -> i32;
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_testConnection<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> jstring {
    match env.new_string("JNI Connection OK - Rust is working!") {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_passthrough<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
) -> JObject<'a> {
    let local_ref = env.new_local_ref(java_bitmap).unwrap_or(JObject::null());
    local_ref
}

fn java_bitmap_to_rust<'a>(env: &mut JNIEnv<'a>, java_bitmap: JObject<'a>) -> Result<Bitmap, jni::errors::Error> {
    let width: jint = env.call_method(&java_bitmap, "getWidth", "()I", &[])?.i()?;
    let height: jint = env.call_method(&java_bitmap, "getHeight", "()I", &[])?.i()?;
    if width <= 0 || height <= 0 {
        return Ok(Bitmap::new(0, 0, vec![]));
    }
    let width = width as usize;
    let height = height as usize;

    // Direct pixel access avoids the int[] -> Vec<i32> -> Vec<u8> full-image copies.
    let raw_env = env.get_raw();
    let raw_bitmap = java_bitmap.as_raw();
    unsafe {
        let mut info = AndroidBitmapInfo {
            flags: 0,
            width: 0,
            height: 0,
            stride: 0,
            format: 0,
        };
        if AndroidBitmap_getInfo(raw_env, raw_bitmap, &mut info) == ANDROID_BITMAP_RESULT_SUCCESS
            && info.format == ANDROID_BITMAP_FORMAT_RGBA_8888
            && info.width as usize == width
            && info.height as usize == height
            && info.stride as usize >= width * 4
        {
            let mut ptr: *mut c_void = std::ptr::null_mut();
            if AndroidBitmap_lockPixels(raw_env, raw_bitmap, &mut ptr) == ANDROID_BITMAP_RESULT_SUCCESS {
                let src = ptr as *const u8;
                let mut pixels_u8 = vec![0u8; width * height * 4];
                let row_bytes = width * 4;
                for y in 0..height {
                    let src_row = src.add(y * info.stride as usize);
                    let dst_row = &mut pixels_u8[y * row_bytes..(y + 1) * row_bytes];
                    // Android ARGB_8888 is laid out little-endian as [B, G, R, A].
                    for i in (0..row_bytes).step_by(4) {
                        dst_row[i] = *src_row.add(i + 2);
                        dst_row[i + 1] = *src_row.add(i + 1);
                        dst_row[i + 2] = *src_row.add(i);
                        dst_row[i + 3] = *src_row.add(i + 3);
                    }
                }
                AndroidBitmap_unlockPixels(raw_env, raw_bitmap);
                return Ok(Bitmap::new(width as u32, height as u32, pixels_u8));
            }
        }
    }
    let _ = env.exception_clear();

    // Fallback for non-ARGB_8888 / hardware / indirect bitmaps.
    let pixels_len = (width * height) as i32;
    let pixels_array = env.new_int_array(pixels_len)?;

    env.call_method(
        &java_bitmap,
        "getPixels",
        "([IIIIIII)V",
        &[
            JValue::Object(&pixels_array),
            JValue::Int(0),
            JValue::Int(width as jint),
            JValue::Int(0),
            JValue::Int(0),
            JValue::Int(width as jint),
            JValue::Int(height as jint),
        ],
    )?;

    let mut pixels_i32 = vec![0i32; pixels_len as usize];
    env.get_int_array_region(pixels_array, 0, &mut pixels_i32)?;

    let mut pixels_u8 = Vec::with_capacity((pixels_len as usize) * 4);
    for &pixel in pixels_i32.iter() {
        let a = ((pixel >> 24) & 0xFF) as u8;
        let r = ((pixel >> 16) & 0xFF) as u8;
        let g = ((pixel >> 8) & 0xFF) as u8;
        let b = (pixel & 0xFF) as u8;
        pixels_u8.push(r);
        pixels_u8.push(g);
        pixels_u8.push(b);
        pixels_u8.push(a);
    }

    Ok(Bitmap::new(width as u32, height as u32, pixels_u8))
}

fn rust_bitmap_to_java<'a>(env: &mut JNIEnv<'a>, bitmap: Bitmap) -> Result<JObject<'a>, jni::errors::Error> {
    let len = (bitmap.width * bitmap.height) as usize;

    let config_class = env.find_class("android/graphics/Bitmap$Config")?;
    let config_obj = env.get_static_field(config_class, "ARGB_8888", "Landroid/graphics/Bitmap$Config;")?.l()?;

    let bitmap_class = env.find_class("android/graphics/Bitmap")?;
    let java_bitmap = env.call_static_method(
        bitmap_class,
        "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;",
        &[
            JValue::Int(bitmap.width as jint),
            JValue::Int(bitmap.height as jint),
            JValue::Object(&config_obj),
        ],
    )?.l()?;

    let raw_env = env.get_raw();
    let raw_bitmap = java_bitmap.as_raw();
    unsafe {
        let mut info = AndroidBitmapInfo {
            flags: 0,
            width: 0,
            height: 0,
            stride: 0,
            format: 0,
        };
        if AndroidBitmap_getInfo(raw_env, raw_bitmap, &mut info) == ANDROID_BITMAP_RESULT_SUCCESS
            && info.format == ANDROID_BITMAP_FORMAT_RGBA_8888
            && info.width == bitmap.width
            && info.height == bitmap.height
            && info.stride as usize >= bitmap.width as usize * 4
        {
            let mut ptr: *mut c_void = std::ptr::null_mut();
            if AndroidBitmap_lockPixels(raw_env, raw_bitmap, &mut ptr) == ANDROID_BITMAP_RESULT_SUCCESS {
                let dst = ptr as *mut u8;
                let width = bitmap.width as usize;
                for y in 0..bitmap.height as usize {
                    let dst_row = dst.add(y * info.stride as usize);
                    for x in 0..width {
                        let src = (y * width + x) * 4;
                        dst_row.add(x * 4).write(bitmap.pixels[src + 2]);
                        dst_row.add(x * 4 + 1).write(bitmap.pixels[src + 1]);
                        dst_row.add(x * 4 + 2).write(bitmap.pixels[src]);
                        dst_row.add(x * 4 + 3).write(bitmap.pixels[src + 3]);
                    }
                }
                AndroidBitmap_unlockPixels(raw_env, raw_bitmap);
                return Ok(java_bitmap);
            }
        }
    }
    let _ = env.exception_clear();

    // Fallback via setPixels.
    let mut pixels_i32 = vec![0i32; len];
    for i in 0..len {
        let r = bitmap.pixels[i * 4];
        let g = bitmap.pixels[i * 4 + 1];
        let b = bitmap.pixels[i * 4 + 2];
        let a = bitmap.pixels[i * 4 + 3];
        pixels_i32[i] = ((a as i32) << 24) | ((r as i32) << 16) | ((g as i32) << 8) | (b as i32);
    }

    let pixels_array = env.new_int_array(len as i32)?;
    env.set_int_array_region(&pixels_array, 0, &pixels_i32)?;

    env.call_method(
        &java_bitmap,
        "setPixels",
        "([IIIIIII)V",
        &[
            JValue::Object(&pixels_array),
            JValue::Int(0),
            JValue::Int(bitmap.width as jint),
            JValue::Int(0),
            JValue::Int(0),
            JValue::Int(bitmap.width as jint),
            JValue::Int(bitmap.height as jint),
        ],
    )?;

    Ok(java_bitmap)
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_scaleFixedRatio<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    target_width: jint,
    target_height: jint,
    use_min: jboolean,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.scale_fixed_ratio(target_width as u32, target_height as u32, use_min != 0);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_centerCrop<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    target_width: jint,
    target_height: jint,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.center_crop(target_width as u32, target_height as u32);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_getInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
) -> jstring {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => {
            return env.new_string("").unwrap().into_raw();
        }
    };

    let info = rust_bitmap.info();

    match env.new_string(info) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_blur<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    radius: jint,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.blur_in_place(radius as u8);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_noise<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    percent: jint,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.noise_in_place(percent as u8);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_effect<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    brightness: jint,
    contrast: jint,
    saturation: jint,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.effect_in_place(brightness as i32, contrast as i32, saturation as i32);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}

#[no_mangle]
pub extern "system" fn Java_jarvay_workpaper_rust_BitmapProcessor_setAlpha<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    java_bitmap: JObject<'a>,
    alpha: jint,
) -> JObject<'a> {
    let mut env = env;
    let rust_bitmap = match java_bitmap_to_rust(&mut env, java_bitmap) {
        Ok(bitmap) => bitmap,
        Err(_) => return JObject::null(),
    };

    let result_bitmap = rust_bitmap.set_alpha(alpha as u8);

    match rust_bitmap_to_java(&mut env, result_bitmap) {
        Ok(java_bitmap) => java_bitmap,
        Err(_) => JObject::null(),
    }
}
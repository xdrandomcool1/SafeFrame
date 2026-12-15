//! Minimal NDK `libjnigraphics` FFI wrapper for zero-copy Android `Bitmap` pixel access.
//! Ships in Android API 8+ (SafeFrame minSdk is 29).

use jni::sys::{jobject, JNIEnv};
use std::ffi::c_void;

pub const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;
pub const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;

#[repr(C)]
#[derive(Debug, Default, Clone, Copy)]
pub struct AndroidBitmapInfo {
    pub width: u32,
    pub height: u32,
    pub stride: u32,
    pub format: i32,
    pub flags: u32,
}

#[link(name = "jnigraphics")]
extern "C" {
    pub fn AndroidBitmap_getInfo(
        env: *mut JNIEnv,
        jbitmap: jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;

    pub fn AndroidBitmap_lockPixels(
        env: *mut JNIEnv,
        jbitmap: jobject,
        addr_ptr: *mut *mut c_void,
    ) -> i32;

    pub fn AndroidBitmap_unlockPixels(env: *mut JNIEnv, jbitmap: jobject) -> i32;
}

/// RAII guard for locked Android `Bitmap` pixels. Always unlocks on drop.
pub struct LockedBitmap {
    env: *mut JNIEnv,
    bitmap: jobject,
    pub info: AndroidBitmapInfo,
    pub ptr: *mut u8,
}

impl LockedBitmap {
    /// Locks an `ARGB_8888` (`ANDROID_BITMAP_FORMAT_RGBA_8888`) Android Bitmap for direct memory access.
    ///
    /// # Safety
    /// `env` must be a valid JNIEnv pointer and `bitmap` a valid non-null `android.graphics.Bitmap` jobject.
    pub unsafe fn lock(env: *mut JNIEnv, bitmap: jobject) -> Option<Self> {
        if env.is_null() || bitmap.is_null() {
            return None;
        }
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(env, bitmap, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
            return None;
        }
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || info.width == 0
            || info.height == 0
            || info.stride < info.width.saturating_mul(4)
        {
            return None;
        }
        let mut raw_ptr: *mut c_void = std::ptr::null_mut();
        if AndroidBitmap_lockPixels(env, bitmap, &mut raw_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
            || raw_ptr.is_null()
        {
            return None;
        }
        Some(Self {
            env,
            bitmap,
            info,
            ptr: raw_ptr as *mut u8,
        })
    }

    #[inline]
    pub fn byte_len(&self) -> usize {
        (self.info.stride as usize).saturating_mul(self.info.height as usize)
    }

    #[inline]
    pub fn as_slice(&self) -> &[u8] {
        unsafe { std::slice::from_raw_parts(self.ptr, self.byte_len()) }
    }

    #[inline]
    pub fn as_mut_slice(&mut self) -> &mut [u8] {
        unsafe { std::slice::from_raw_parts_mut(self.ptr, self.byte_len()) }
    }
}

impl Drop for LockedBitmap {
    fn drop(&mut self) {
        unsafe {
            let _ = AndroidBitmap_unlockPixels(self.env, self.bitmap);
        }
    }
}

package com.childsafety.engine.capture

import org.junit.Assert.assertNotNull
import org.junit.Test

class ScreenFrameProcessorTest {

    @Test
    fun testAllocateSurfaceImage() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)

        val surfaceImageClass = Class.forName("android.media.ImageReader\$SurfaceImage")
        val image = allocateInstance.invoke(unsafe, surfaceImageClass)
        assertNotNull("SurfaceImage allocated", image)

        val surfacePlaneClass = Class.forName("android.media.ImageReader\$SurfaceImage\$SurfacePlane")
        val plane = allocateInstance.invoke(unsafe, surfacePlaneClass)
        assertNotNull("SurfacePlane allocated", plane)
    }
}

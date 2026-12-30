package com.nadim.bikepart

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LauncherIconTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun render(drawable: Drawable, size: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
        }

    @Test fun bothLauncherAliasesUseTheApprovedAdaptiveColorsAndSilhouette() {
        val blue = Color.parseColor("#234D94")
        val white = Color.parseColor("#F7FAFF")
        for (resId in listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)) {
            val icon = context.getDrawable(resId) as AdaptiveIconDrawable
            val background = render(icon.background, 108)
            assertEquals("approved background", blue, background.getPixel(54, 54))
            val foreground = render(icon.foreground, 108)
            assertEquals("sprocket top tooth", white, foreground.getPixel(54, 25))
            assertEquals("Sprocket B stem", white, foreground.getPixel(45, 54))
            assertEquals("letter counter stays transparent", 0, Color.alpha(foreground.getPixel(54, 48)))
            assertEquals("outer safe area stays transparent", 0, Color.alpha(foreground.getPixel(0, 0)))
            assertNotNull("themed icon", icon.monochrome)
            val mono = render(requireNotNull(icon.monochrome), 108)
            for ((x, y) in listOf(54 to 25, 45 to 54)) assertEquals(255, Color.alpha(mono.getPixel(x, y)))
            for ((x, y) in listOf(54 to 48, 0 to 0)) assertEquals(0, Color.alpha(mono.getPixel(x, y)))
            val masked = render(icon, 216)
            val pixels = IntArray(216 * 216).also { masked.getPixels(it, 0, 216, 0, 0, 216, 216) }
            assertTrue("visible approved blue", pixels.count { it == blue } > 1000)
            assertTrue("visible approved mark", pixels.count { it == white } > 1000)
            val file = File(context.getExternalFilesDir(null), if (resId == R.mipmap.ic_launcher) "sprocket-adaptive.png" else "sprocket-round.png")
            file.outputStream().use { masked.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (resId == R.mipmap.ic_launcher) File(context.getExternalFilesDir(null), "sprocket-monochrome.png").outputStream().use { mono.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val iconFromPackage = context.packageManager.getApplicationIcon(context.applicationInfo)
        assertTrue("manifest still points to an adaptive launcher icon", iconFromPackage is AdaptiveIconDrawable)
    }
}

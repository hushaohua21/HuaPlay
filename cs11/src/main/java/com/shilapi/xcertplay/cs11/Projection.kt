package com.shilapi.xcertplay.cs11

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import com.shilapi.xcertplay.AirPlayIconSizing
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.cs11.Option.*
import java.io.ByteArrayOutputStream
import java.io.File

internal class VehicleIcon(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "vehicle.png"))

    fun reset() = file.delete()

    fun decodeImage(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        fun decode() = requireNotNull(context.contentResolver.openInputStream(uri)).use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        decode()
        val size = AirPlayIconSizing.MAX_PIXELS
        require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384)
        bounds.inJustDecodeBounds = false
        bounds.inSampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > size * 4) bounds.inSampleSize *= 2
        return requireNotNull(decode())
    }

    fun save(icon: Bitmap) {
        require(icon.width == icon.height && icon.width <= AirPlayIconSizing.MAX_PIXELS)
        val stream = file.startWrite()
        try {
            check(icon.compress(Bitmap.CompressFormat.PNG, 100, stream))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun load(): AirPlayIcon {
        val encoded = runCatching { AirPlayIconSizing.fit(file.readFully()) }.getOrNull()
        if (encoded != null) return AirPlayIcon(encoded.first, encoded.first, encoded.second)
        val size = AirPlayIconSizing.MAX_PIXELS
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        @Suppress("DEPRECATION")
        context.resources.getDrawable(R.mipmap.ic_huaplay).apply {
            setBounds(0, 0, size, size)
            draw(android.graphics.Canvas(bitmap))
        }
        val output = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        return AirPlayIcon(size, size, output.toByteArray())
    }
}

internal fun Options.canvas(mode: DisplayMode, windowWidth: Int = 0, windowHeight: Int = 0): AirPlayDisplayConfig {
    val base = when {
        number(SHAPE) == 1 && windowWidth > 0 && windowHeight > 0 ->
            mode.display().copy(widthPixels = windowWidth, heightPixels = windowHeight)
        number(SHAPE) == 2 -> mode.display().copy(widthPixels = mode.height)
        else -> mode.display()
    }
    val native = number(CORNERS) == com.shilapi.xcertplay.CarPlayBlackCornerOverlay.IPHONE_MASK
    val disableInsets = native || number(CORNERS) == SQUARE_CORNERS
    val scaled = CarPlayDisplayScale.applyPercent(base, number(SCALE))
    val width = scaled.widthPixels
    val height = scaled.heightPixels
    val length = number(LENGTH)
    val mm = if (length == 0) null else AirPlayDisplaySettings.resolvePhysicalSizeMm(
        width, height, width, height, length, AirPlayPhysicalSizeBasis.entries[number(BASIS)])
    val edge = when (number(DOCK)) {
        1 -> AirPlayInfoPlist.DOCK_EDGE_DRIVER_SIDE
        2 -> AirPlayInfoPlist.DOCK_EDGE_BOTTOM
        else -> null
    }
    return scaled.copy(
        widthPhysicalMm = mm?.widthMm, heightPhysicalMm = mm?.heightMm,
        fps = number(FPS).takeIf { it > 0 } ?: mode.fps,
        safeArea = if (disableInsets) null else AirPlayInsets(height * number(TOP) / 100, height * number(BOTTOM) / 100,
            width * number(LEFT) / 100, width * number(RIGHT) / 100),
        safeAreaDrawOutside = !native && enabled(OUTSIDE),
        mainDisplayCornerMasks = if (disableInsets) true else null,
        mainDisplayDisableSafeArea = disableInsets,
        useIphoneCornerMask = native,
        viewAreas = edge?.let { listOf(AirPlayViewArea(width, height, dockEdge = it)) },
    )
}

internal fun Options.offer(base: AirPlayConfig, mode: DisplayMode, icon: AirPlayIcon, wireless: Boolean,
    hevcAvailable: Boolean, display: AirPlayDisplayConfig = canvas(mode)): AirPlayConfig = base.copy(
    main = display, icons = listOf(icon), manufacturer = get(MAKER), model = get(MODEL),
    oemLabel = get(LABEL), rightHandDrive = enabled(RHD), hevc = enabled(HEVC) && hevcAvailable,
    callAtCallRate = enabled(CALL_RATE), speechWithout8And16Khz = !wireless && enabled(CLEAR_NAV),
    mediaSeekKeys = enabled(SEEK),
    mainBufferedAudio = enabled(BUFFERED),
    declareAutomaticAppearance = enabled(APPEARANCE),
).forTransport(wireless)

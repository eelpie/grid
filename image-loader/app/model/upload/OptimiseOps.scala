package model.upload

import app.photofox.vipsffm.{VImage, VipsHelper}
import com.gu.mediaservice.lib.imaging.ImageOperations
import com.gu.mediaservice.lib.logging.{GridLogging, LogMarker, MarkerMap, Stopwatch}
import com.gu.mediaservice.lib.{BrowserViewableImage, ImageWrapper}
import com.gu.mediaservice.model._

import java.io.File
import java.lang.foreign.Arena
import scala.concurrent.{ExecutionContext, Future}

trait OptimiseOps {
  def toOptimisedFile(imageWrapper: ImageWrapper, orientationMetadata: Option[OrientationMetadata], optimisedMimeType: MimeType, tempDir: File)
                     (implicit ec: ExecutionContext, logMarker: LogMarker): Future[(File, MimeType)]
  def shouldOptimise(browserViewableImage: BrowserViewableImage): Option[MimeType]
}

class OptimiseWithPngQuant(imageOperations: ImageOperations) extends OptimiseOps with GridLogging {

  private val maxOptimisedImageDimension: Int = 3840

  def toOptimisedFile(imageWrapper: ImageWrapper, orientationMetadata: Option[OrientationMetadata], optimisedMimeType: MimeType, tempDir: File)
                     (implicit ec: ExecutionContext, logMarker: LogMarker): Future[(File, MimeType)] = {

    val marker = MarkerMap(
      "fileName" -> imageWrapper.file.getName
    )

    Stopwatch("toOptimisedFile") {
      imageOperations.transformImage(imageWrapper.file, orientationMetadata: Option[OrientationMetadata], tempDir, optimisedMimeType, quantise = false, maxDimension = Some(maxOptimisedImageDimension))
    }(marker)
  }

  def shouldOptimise(browserViewableImage: BrowserViewableImage): Option[MimeType] = {
    // Decide which source images we feel will be slow to render in the UI.
    // These are the ones we will generate an optimised image for.
    val mimeType = browserViewableImage.mimeType

    val arena = Arena.ofConfined()
    val image = VImage.newFromFile(arena, browserViewableImage.file.getAbsolutePath)
    val numberOfBands = VipsHelper.image_get_bands(image.getUnsafeStructAddress)
    val hasAlpha = imageOperations.hasAlpha(image)(arena)
    val isTrueColour = numberOfBands >= 3
    arena.close()

    val format = Avif

    val x = if (mimeType == Png) {
      if (isTrueColour && !hasAlpha) {
        logger.info(s"shouldOptimise choosing $format because true colour $Png with no alpha")
        Some(format)
      } else {
        None
      }
    } else if (mimeType == Tiff) {
      if (isTrueColour && !hasAlpha) {
        logger.info(s"shouldOptimise choosing $format because true colour $Tiff with no alpha")
        Some(format)
      } else {
        logger.info(s"shouldOptimise choosing $format because $Tiff with alpha")
        Some(format)
      }
    } else {
      None
    }

    val fileSize = browserViewableImage.file.length()
    val y = x.orElse {
      if (fileSize > OptimiseWithPngQuant.LargeFileThresholdBytes) {
        logger.info(s"shouldOptimise choosing $format because $mimeType file size $fileSize bytes exceeds ${OptimiseWithPngQuant.LargeFileThresholdBytes} bytes")
        Some(format)
      } else {
        None
      }
    }
    logger.info(s"shouldOptimise $browserViewableImage: $y")
    y
  }

}

object OptimiseWithPngQuant {
  // Source images larger than this are slow to load in the UI regardless of format
  val LargeFileThresholdBytes: Long = 10L * 1024 * 1024
}

package model

import _root_.play.api.libs.json._
import _root_.play.api.libs.ws.WSRequest
import com.gu.mediaservice.lib.ImageIngestOperations.{embeddingKeyFromId, fileKeyFromId, optimisedPngKeyFromId}
import com.gu.mediaservice.lib._
import com.gu.mediaservice.lib.auth.Authentication
import com.gu.mediaservice.lib.aws.{Embedder, S3, S3Bucket, S3Object}
import com.gu.mediaservice.lib.cleanup.ImageProcessor
import com.gu.mediaservice.lib.config.InstanceForRequest
import com.gu.mediaservice.lib.imaging.ImageOperations
import com.gu.mediaservice.lib.logging.{GridLogging, LogMarker, Stopwatch}
import com.gu.mediaservice.lib.net.URI
import com.gu.mediaservice.model.{Embedding, Image, Instance, MimeType, Png, UploadInfo}
import com.gu.mediaservice.{GridClient, ImageDataMerger}
import lib.imaging.{MimeTypeDetection, NoSuchImageExistsInS3}
import lib.{DigestedFile, ImageLoaderConfig}
import model.upload.{OptimiseOps, UploadRequest}
import org.apache.commons.io.IOUtils
import org.joda.time.{DateTime, DateTimeZone}
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.services.s3.model.GetObjectResponse

import java.io.{File, FileOutputStream}
import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.jdk.CollectionConverters._

object Projector {

  import Uploader.toImageUploadOpsCfg

  def apply(config: ImageLoaderConfig, s3: S3, imageOps: ImageOperations, processor: ImageProcessor, auth: Authentication, maybeEmbedder: Option[Embedder], optimiseOps: OptimiseOps)(implicit ec: ExecutionContext): Projector
  = new Projector(toImageUploadOpsCfg(config), s3, imageOps, processor, auth, maybeEmbedder, optimiseOps)
}

case class S3FileExtractedMetadata(
  uploadedBy: String,
  uploadTime: DateTime,
  uploadFileName: Option[String],
  identifiers: Map[String, String],
  isFeedUpload: Option[Boolean],
)

object S3FileExtractedMetadata {

  def apply(lastModified: DateTime, userMetadata: Map[String, String]): S3FileExtractedMetadata = {
    val fileUserMetadata = userMetadata.map { case (key, value) =>
      // Fix up the contents of the metadata.
      (
        // The keys used to be named with underscores instead of dashes but due to localstack being written in Python
        // this didn't work locally (see https://github.com/localstack/localstack/issues/459)
        key.replaceAll("_", "-"),
        // The values are now all URL encoded and it is assumed safe to decode historical values too (based on the tested corpus)
        URI.decode(value)
      )
    }

    val uploadedBy = fileUserMetadata.getOrElse(ImageStorageProps.uploadedByMetadataKey, "re-ingester")
    val uploadedTimeRaw = fileUserMetadata.get(ImageStorageProps.uploadTimeMetadataKey).map(new DateTime(_).withZone(DateTimeZone.UTC))
    val uploadTime = uploadedTimeRaw.getOrElse(lastModified)
    val identifiers = fileUserMetadata.filter{ case (key, _) =>
      key.startsWith(ImageStorageProps.identifierMetadataKeyPrefix)
    }.map{ case (key, value) =>
      key.stripPrefix(ImageStorageProps.identifierMetadataKeyPrefix) -> value
    }
    val isFeedUpload = fileUserMetadata.get(ImageStorageProps.isFeedUploadMetadataKey).map(_.toBoolean)

    val uploadFileName = fileUserMetadata.get(ImageStorageProps.filenameMetadataKey)

    S3FileExtractedMetadata(
      uploadedBy = uploadedBy,
      uploadTime = uploadTime,
      uploadFileName = uploadFileName,
      identifiers = identifiers,
      isFeedUpload = isFeedUpload,
    )
  }
}

class Projector(config: ImageUploadOpsCfg,
                s3: S3,
                imageOps: ImageOperations,
                processor: ImageProcessor,
                auth: Authentication,
                maybeEmbedder: Option[Embedder],
                optimiseOps: OptimiseOps) extends GridLogging with InstanceForRequest {

  private val imageUploadProjectionOps = new ImageUploadProjectionOps(config, imageOps, processor, s3, maybeEmbedder, optimiseOps)

  def projectS3ImageById(imageId: String, tempFile: File, gridClient: GridClient, onBehalfOfFn: WSRequest => WSRequest)
                        (implicit ec: ExecutionContext, logMarker: LogMarker, instance: Instance): Future[Option[Image]] = {
    Future {
      import ImageIngestOperations.fileKeyFromId
      val s3Key = fileKeyFromId(imageId)

        if (!s3.doesObjectExist(config.originalFileBucket, s3Key))
        throw new NoSuchImageExistsInS3(config.originalFileBucket.name, s3Key)

      val s3Source = Stopwatch(s"object exists, getting s3 object at s3://${config.originalFileBucket.name}/$s3Key to perform Image projection"){
        s3.getObject(config.originalFileBucket, s3Key)
      }(logMarker)

      try {
        val digestedFile = getSrcFileDigestForProjection(s3Source, imageId, tempFile)
        val lastModifiedInstant = s3Source.response().lastModified()
        val extractedS3Meta = S3FileExtractedMetadata(new DateTime(lastModifiedInstant.toEpochMilli).withZone(DateTimeZone.UTC), s3Source.response().metadata().asScala.toMap)
        val finalImageFuture = projectImage(digestedFile, extractedS3Meta, gridClient, onBehalfOfFn)
        finalImageFuture.map(Some(_))
      } finally {
        s3Source.close()
      }
    }.flatten
  }

  private def getSrcFileDigestForProjection(s3Src: ResponseInputStream[GetObjectResponse], imageId: String, tempFile: File) = {
    val fos = new FileOutputStream(tempFile)
    try {
      IOUtils.copy(s3Src, fos)
      DigestedFile(tempFile, imageId)
    } finally {
      fos.close()
    }
  }

  def projectImage(srcFileDigest: DigestedFile,
                   extractedS3Meta: S3FileExtractedMetadata,
                   gridClient: GridClient,
                   onBehalfOfFn: WSRequest => WSRequest)
                  (implicit ec: ExecutionContext, logMarker: LogMarker, instance: Instance): Future[Image] = {
    val DigestedFile(tempFile_, id_) = srcFileDigest

    val identifiers_ = extractedS3Meta.identifiers
    val uploadInfo_ = UploadInfo(filename = extractedS3Meta.uploadFileName, isFeedUpload = extractedS3Meta.isFeedUpload)

    MimeTypeDetection.guessMimeType(tempFile_) match {
      case scala.util.Left(unsupported) => Future.failed(unsupported)
      case scala.util.Right(mimeType) =>
        val uploadRequest = UploadRequest(
          imageId = id_,
          tempFile = tempFile_,
          mimeType = Some(mimeType),
          uploadTime = extractedS3Meta.uploadTime,
          uploadedBy = extractedS3Meta.uploadedBy,
          identifiers = identifiers_,
          uploadInfo = uploadInfo_,
          instance = instance, // TODO careful with this one!
        )

        imageUploadProjectionOps.projectImageFromUploadRequest(uploadRequest) flatMap (
          image => ImageDataMerger.aggregate(image, gridClient, onBehalfOfFn)
        )
    }
  }
}

class ImageUploadProjectionOps(config: ImageUploadOpsCfg,
                               imageOps: ImageOperations,
                               processor: ImageProcessor,
                               s3: S3,
                               maybeEmbedder: Option[Embedder],
                               optimiseOps: OptimiseOps
) extends GridLogging {

  import Uploader.fromUploadRequestShared


  def projectImageFromUploadRequest(uploadRequest: UploadRequest)
                                   (implicit ec: ExecutionContext, logMarker: LogMarker, instance: Instance): Future[Image] = {
    val dependenciesWithProjectionsOnly: ImageUploadOpsDependencies = ImageUploadOpsDependencies(
      config,
      imageOps,
      projectOriginalFileAsS3Model,
      projectThumbnailFileAsS3Model,
      projectOptimisedPNGFileAsS3Model,
      // Projection never uploads, so an optimised file created here would be indexed but not exist in S3.
      // Images with no optimised file in S3 are projected without one.
      createOptimisedFile = (_, _, _, _) => Future.successful(None),
      // Projection reuses a previously-computed embedding via tryFetchEmbedding below,
      // and projectEmbeddingSourceAsS3Model never uploads the source image, so recreating it here would be wasted work.
      createEmbeddingsSource = (_, _, _) => Future.successful(None),
      projectEmbeddingSourceAsS3Model,
      tryFetchThumbFile = fetchThumbFile,
      tryFetchOptimisedFile = fetchOptimisedFile,
      tryFetchEmbedding = fetchEmbeddingResult,
      maybeEmbedder = maybeEmbedder,
    )

    fromUploadRequestShared(uploadRequest, dependenciesWithProjectionsOnly, processor, optimiseOps).map(_._1)
  }

  private def projectOriginalFileAsS3Model(storableOriginalImage: StorableOriginalImage) =
    Future.successful(storableOriginalImage.toProjectedS3Object(config.originalFileBucket))

  private def projectThumbnailFileAsS3Model(storableThumbImage: StorableThumbImage) =
    Future.successful(storableThumbImage.toProjectedS3Object(config.thumbBucket))

  private def projectOptimisedPNGFileAsS3Model(storableOptimisedImage: StorableOptimisedImage) =
    Future.successful(storableOptimisedImage.toProjectedS3Object(config.originalFileBucket))

  private def projectEmbeddingSourceAsS3Model(storableEmbeddingSourceImage: Option[StorableEmbeddingSourceImage]): Future[Option[S3Object]] = {
    Future.successful {
      storableEmbeddingSourceImage.map { storableEmbeddingSourceImage =>
        storableEmbeddingSourceImage.toProjectedS3Object(config.embedSourceBucket)
      }
    }
  }

  private def fetchEmbeddingResult(imageId: String, instance: Instance)(implicit ec: ExecutionContext, logMarker: LogMarker): Future[Option[Embedding]] = {
    val key = embeddingKeyFromId(imageId)(instance)
    val doesResultExist = Future { s3.doesObjectExist(config.embeddingsBucket, key) } recover { case _ => false }
    doesResultExist.flatMap {
      case false =>
        logger.warn(logMarker, s"embedding did not exist in bucket ${config.embeddingsBucket} at key $key")
        Future.successful(None) // falls back to no previously computed embedding
      case true =>
        Future {
          s3.getObjectAsString(config.embeddingsBucket, key).flatMap { json =>
            Json.parse(json).validate[Embedding].asOpt
          }
        }
    }
  }

  private def fetchThumbFile(
    imageId: String, outFile: File, instance: Instance)(implicit ec: ExecutionContext, logMarker: LogMarker): Future[Option[(File, MimeType)]] = {
    val key = fileKeyFromId(imageId)(instance)
    fetchFile(config.thumbBucket, key, outFile)
  }

  private def fetchOptimisedFile(
    imageId: String, optimisedMimeType: MimeType, outFile: File, instance: Instance
  )(implicit ec: ExecutionContext, logMarker: LogMarker): Future[Option[(File, MimeType)]] = {
    val key = optimisedPngKeyFromId(imageId)(instance)

    fetchFile(config.originalFileBucket, key, outFile)
  }

  private def fetchFile(
    bucket: S3Bucket, key: String, outFile: File
  )(implicit ec: ExecutionContext, logMarker: LogMarker): Future[Option[(File, MimeType)]] = {
    logger.info(logMarker, s"Trying fetch existing image from S3 bucket - ${bucket.name} at key $key")
    val doesFileExist = Future { s3.doesObjectExist(bucket, key) } recover { case _ => false }
    doesFileExist.flatMap {
      case false =>
        logger.warn(logMarker, s"image did not exist in bucket ${bucket.name} at key $key")
        Future.successful(None) // falls back to creating from original file
      case true =>
        val obj = s3.getObject(bucket, key)
        val fos = new FileOutputStream(outFile)
        try {
          IOUtils.copy(obj, fos)
        } finally {
          fos.close()
          obj.close()
        }

        MimeTypeDetection.guessMimeType(outFile) match {
          case Right(mimeType) => Future.successful(Some((outFile, mimeType)))
          case Left(e) => Future.failed(e)
        }
    }
  }

}

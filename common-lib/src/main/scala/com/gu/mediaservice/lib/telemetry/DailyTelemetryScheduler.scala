package com.gu.mediaservice.lib.telemetry

import com.gu.mediaservice.lib.auth.ApiAccessor
import com.gu.mediaservice.lib.aws.{S3, S3Bucket}
import com.gu.mediaservice.lib.config.CommonConfig
import com.gu.mediaservice.lib.logging.GridLogging
import org.apache.pekko.actor.{Cancellable, Scheduler}

import java.time.Instant
import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

class DailyTelemetryScheduler(bucket: S3Bucket,
                              config: CommonConfig,
                              telemetry: Telemetry,
                              telemetrySecret: String,
                             )(implicit ec: ExecutionContext) extends GridLogging {

  private var cancellable: Option[Cancellable] = None

  val s3 = new S3(config)
  private val apiKeyTelemetry = new ApiKeyTelemetry(telemetry, telemetrySecret)
  def start(scheduler: Scheduler): Unit = {
    cancellable = Some(scheduler.scheduleAtFixedRate(Duration.Zero, 1.day)(() => {{
      logger.info("Running daily telemetry scheduler")
      fetchAll().map { keys =>
        val apiData = keys.values.toList
        logger.info(s"Sending telemetry for ${apiData.size} API keys")
        apiKeyTelemetry.send(apiData)
      }.recover {
        case NonFatal(e) => logger.error(s"Daily telemetry failed", e)
      }
    }}))
  }

  private def fetchAll(): Future[Map[String, ApiKeyData]] =
    s3.listPaginating(bucket, None).map { objects =>
      (for {
        s3Object <- objects
        lastModified <- s3Object.metadata.objectMetadata.lastModified
        key = bucket.keyFromURL(s3Object.uri)
        content <- s3.getObjectAsString(bucket, key)
        apiKeyData <- toApiKeyData(key, content, lastModified.toDate.toInstant)
      } yield content -> apiKeyData).toMap
    }

  private def toApiKeyData(key: String, content: String, lastModified: Instant): Option[ApiKeyData] = {
    val tags = s3.getObjectTags(bucket, key)
    val version = tags.getOrElse("schema", "v1")
    val ttl = tags.get("ttl")
    try {
      Some(ApiKeyData(ApiAccessor(content), lastModified, version, ttl))
    } catch {
      case NonFatal(_) =>
        logger.error("Skipping invalid API key configuration in telemetry")
        None
    }
  }

  def stop(): Unit = cancellable.foreach(_.cancel())
}
